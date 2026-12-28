package org.paperlight.ereader.parsers

import android.os.ParcelFileDescriptor
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.zip.Inflater
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * Lightweight, zero-dependency random-access archive abstraction supporting:
 * 1. Standard native [ZipFile] fast path for healthy local files.
 * 2. Pure-NIO [LenientZipArchive] fallback for:
 *    - EPUB/CBZ files with duplicate Central Directory entries (which Android's ZipFile rejects
 *      with "invalid CEN header (duplicate entry)").
 *    - Zero-copy random-access reading directly from a seekable [ParcelFileDescriptor] (e.g. a
 *      600 MB+ content:// EPUB or CBZ from SAF/Downloads without copying it into cacheDir).
 *    - ZIP64 archives.
 */
interface ZipArchive : Closeable {
    data class ArchiveEntry(
        val name: String,
        val size: Long,
        val isDirectory: Boolean
    )

    fun listEntries(): List<ArchiveEntry>
    fun findEntry(rawPath: String): ArchiveEntry?
    fun readEntryBytes(entry: ArchiveEntry, maxBytes: Long = DEFAULT_MAX_ENTRY_BYTES): ByteArray?
    fun readEntryBytesByName(rawPath: String, maxBytes: Long = DEFAULT_MAX_ENTRY_BYTES): ByteArray? {
        val e = findEntry(rawPath) ?: return null
        return readEntryBytes(e, maxBytes)
    }

    companion object {
        const val DEFAULT_MAX_ENTRY_BYTES = 16L * 1024L * 1024L

        fun open(file: File): ZipArchive {
            return try {
                StdZipArchive(ZipFile(file))
            } catch (e: ZipException) {
                LenientZipArchive.open(file)
            } catch (e: IllegalArgumentException) {
                LenientZipArchive.open(file)
            }
        }

        /**
         * Opens a seekable [ParcelFileDescriptor] directly with zero bytes copied.
         * Takes ownership of [pfd] on success; if this method throws, the caller must close [pfd].
         */
        fun open(pfd: ParcelFileDescriptor): ZipArchive = LenientZipArchive.open(pfd)

        fun urlDecodeIfEncoded(s: String): String {
            if (s.indexOf('%') < 0) return s
            return try {
                java.net.URLDecoder.decode(s, "UTF-8")
            } catch (_: Throwable) {
                s
            }
        }
    }
}

private class StdZipArchive(private val zf: ZipFile) : ZipArchive {

    override fun listEntries(): List<ZipArchive.ArchiveEntry> {
        val out = ArrayList<ZipArchive.ArchiveEntry>()
        val e = zf.entries()
        while (e.hasMoreElements()) {
            val ze = e.nextElement()
            out.add(ZipArchive.ArchiveEntry(ze.name, ze.size, ze.isDirectory))
        }
        return out
    }

    override fun findEntry(rawPath: String): ZipArchive.ArchiveEntry? {
        val ze = findZipEntry(rawPath) ?: return null
        return ZipArchive.ArchiveEntry(ze.name, ze.size, ze.isDirectory)
    }

    override fun readEntryBytes(entry: ZipArchive.ArchiveEntry, maxBytes: Long): ByteArray? {
        val ze = zf.getEntry(entry.name) ?: findZipEntry(entry.name) ?: return null
        val knownSize = ze.size
        if (knownSize > maxBytes) return null
        return readZipEntryBytes(zf, ze, maxBytes)
    }

    override fun readEntryBytesByName(rawPath: String, maxBytes: Long): ByteArray? {
        val ze = findZipEntry(rawPath) ?: return null
        if (ze.size > maxBytes) return null
        return readZipEntryBytes(zf, ze, maxBytes)
    }

    private fun findZipEntry(rawPath: String): ZipEntry? {
        zf.getEntry(rawPath)?.let { return it }
        val trimmed = if (rawPath.startsWith('/')) rawPath.substring(1) else rawPath
        if (trimmed !== rawPath) {
            zf.getEntry(trimmed)?.let { return it }
        }
        if (trimmed.indexOf('%') >= 0) {
            val decoded = ZipArchive.urlDecodeIfEncoded(trimmed)
            if (decoded != trimmed) {
                zf.getEntry(decoded)?.let { return it }
            }
        }
        return null
    }

    private fun readZipEntryBytes(zf: ZipFile, entry: ZipEntry, maxBytes: Long): ByteArray? {
        val knownSize = entry.size
        if (knownSize in 1L..maxBytes) {
            val size = knownSize.toInt()
            val out = ByteArray(size)
            var offset = 0
            zf.getInputStream(entry).use { input ->
                while (offset < size) {
                    val read = input.read(out, offset, size - offset)
                    if (read <= 0) break
                    offset += read
                }
                if (offset == size) {
                    val extra = input.read()
                    if (extra < 0) return out
                    val baos = ByteArrayOutputStream((size + 4096).coerceAtMost(maxBytes.toInt()))
                    baos.write(out, 0, offset)
                    baos.write(extra)
                    val buf = ByteArray(16 * 1024)
                    var total = offset + 1L
                    while (true) {
                        val r = input.read(buf)
                        if (r <= 0) break
                        total += r
                        if (total > maxBytes) return null
                        baos.write(buf, 0, r)
                    }
                    return baos.toByteArray()
                }
                return out.copyOf(offset)
            }
        }
        zf.getInputStream(entry).use { input ->
            val baos = ByteArrayOutputStream(8192)
            val buf = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val r = input.read(buf)
                if (r <= 0) break
                total += r
                if (total > maxBytes) return null
                baos.write(buf, 0, r)
            }
            return baos.toByteArray()
        }
    }

    override fun close() {
        try {
            zf.close()
        } catch (_: Throwable) {
        }
    }
}

/**
 * Pure positional FileChannel ZIP reader that tolerates duplicate Central Directory entries
 * and reads directly from seekable ParcelFileDescriptors without copying.
 */
class LenientZipArchive private constructor(
    private val closeables: List<Closeable>,
    private val channel: FileChannel,
    private val fileSize: Long,
    private val entryList: List<ZipArchive.ArchiveEntry>,
    private val byName: HashMap<String, InternalEntry>
) : ZipArchive {

    private class InternalEntry(
        val name: String,
        val method: Int,
        val compressedSize: Long,
        val uncompressedSize: Long,
        val localHeaderOffset: Long,
        val isDirectory: Boolean
    )

    override fun listEntries(): List<ZipArchive.ArchiveEntry> = entryList

    override fun findEntry(rawPath: String): ZipArchive.ArchiveEntry? {
        val ie = findInternal(rawPath) ?: return null
        return ZipArchive.ArchiveEntry(ie.name, ie.uncompressedSize, ie.isDirectory)
    }

    override fun readEntryBytes(entry: ZipArchive.ArchiveEntry, maxBytes: Long): ByteArray? {
        val ie = byName[entry.name] ?: findInternal(entry.name) ?: return null
        return readInternal(ie, maxBytes)
    }

    override fun readEntryBytesByName(rawPath: String, maxBytes: Long): ByteArray? {
        val ie = findInternal(rawPath) ?: return null
        return readInternal(ie, maxBytes)
    }

    private fun findInternal(rawPath: String): InternalEntry? {
        byName[rawPath]?.let { return it }
        val trimmed = if (rawPath.startsWith('/')) rawPath.substring(1) else rawPath
        if (trimmed !== rawPath) {
            byName[trimmed]?.let { return it }
        }
        if (trimmed.indexOf('%') >= 0) {
            val decoded = ZipArchive.urlDecodeIfEncoded(trimmed)
            if (decoded != trimmed) {
                byName[decoded]?.let { return it }
            }
        }
        return null
    }

    private fun readInternal(entry: InternalEntry, maxBytes: Long): ByteArray? {
        if (entry.isDirectory) return ByteArray(0)
        if (entry.uncompressedSize > maxBytes) return null
        val lfhOffset = entry.localHeaderOffset
        if (lfhOffset < 0L || lfhOffset + 30L > fileSize) return null

        val lfh = ByteArray(30)
        if (readFully(channel, lfh, lfhOffset) < 30) return null
        val lfhBuf = ByteBuffer.wrap(lfh).order(ByteOrder.LITTLE_ENDIAN)
        if (lfhBuf.int != SIG_LFH) return null
        val nameLen = lfhBuf.getShort(26).toInt() and 0xFFFF
        val extraLen = lfhBuf.getShort(28).toInt() and 0xFFFF
        val dataOffset = lfhOffset + 30L + nameLen + extraLen
        val compSize = entry.compressedSize
        if (compSize < 0L || dataOffset + compSize > fileSize) return null
        if (compSize == 0L && entry.uncompressedSize == 0L) return ByteArray(0)

        return when (entry.method) {
            METHOD_STORE -> {
                if (compSize > maxBytes) return null
                val out = ByteArray(compSize.toInt())
                val read = readFully(channel, out, dataOffset)
                if (read == out.size) out else out.copyOf(read)
            }
            METHOD_DEFLATE -> inflateFromChannel(dataOffset, compSize, entry.uncompressedSize, maxBytes)
            else -> null
        }
    }

    private fun inflateFromChannel(
        dataOffset: Long,
        compSize: Long,
        uncompSize: Long,
        maxBytes: Long
    ): ByteArray? {
        val inflater = Inflater(true)
        try {
            val inBuf = ByteArray(minOf(compSize, 32L * 1024L).toInt().coerceAtLeast(1))
            val useDirect = uncompSize in 1L..maxBytes
            val directOut = if (useDirect) ByteArray(uncompSize.toInt()) else null
            var directPos = 0
            var baos: ByteArrayOutputStream? = null
            var totalOut = 0L
            var scratch: ByteArray? = null

            var pos = dataOffset
            var remaining = compSize
            var inputDone = false

            while (!inflater.finished()) {
                if (inflater.needsInput()) {
                    if (remaining <= 0L) {
                        if (inputDone) break
                        // Standard Inflater(true) needs a single dummy byte at EOF in rare streams
                        inflater.setInput(DUMMY_EOF_BYTE, 0, 1)
                        inputDone = true
                    } else {
                        val toRead = minOf(remaining, inBuf.size.toLong()).toInt()
                        val r = readFully(channel, inBuf, pos, toRead)
                        if (r <= 0) break
                        pos += r
                        remaining -= r
                        inflater.setInput(inBuf, 0, r)
                    }
                }
                if (directOut != null && baos == null && directPos < directOut.size) {
                    val produced = inflater.inflate(directOut, directPos, directOut.size - directPos)
                    if (produced > 0) {
                        directPos += produced
                        totalOut += produced
                    } else if (inflater.needsDictionary()) {
                        return null
                    } else if (inputDone && inflater.remaining == 0) {
                        break
                    }
                } else {
                    val buf = scratch ?: ByteArray(if (useDirect) 16 * 1024 else 32 * 1024).also { scratch = it }
                    val produced = inflater.inflate(buf, 0, buf.size)
                    if (produced > 0) {
                        totalOut += produced
                        if (totalOut > maxBytes) return null
                        val outStream = baos ?: ByteArrayOutputStream(
                            (totalOut + 4096L).coerceAtMost(maxBytes).toInt()
                        ).also {
                            if (directOut != null && directPos > 0) it.write(directOut, 0, directPos)
                            baos = it
                        }
                        outStream.write(buf, 0, produced)
                    } else if (inflater.needsDictionary()) {
                        return null
                    } else if (inputDone && inflater.remaining == 0) {
                        break
                    }
                }
            }
            val overflow = baos
            if (overflow != null) return overflow.toByteArray()
            if (directOut != null) {
                return if (directPos == directOut.size) directOut else directOut.copyOf(directPos)
            }
            return ByteArray(0)
        } finally {
            inflater.end()
        }
    }

    override fun close() {
        for (c in closeables) {
            try {
                c.close()
            } catch (_: Throwable) {
            }
        }
    }

    companion object {
        private const val SIG_LFH = 0x04034B50
        private const val SIG_CDH = 0x02014B50
        private const val SIG_EOCD = 0x06054B50
        private const val SIG_ZIP64_LOCATOR = 0x07064B50
        private const val SIG_ZIP64_EOCD = 0x06064B50
        private const val METHOD_STORE = 0
        private const val METHOD_DEFLATE = 8
        private const val MAX_CD_BYTES = 64L * 1024L * 1024L
        private val DUMMY_EOF_BYTE = ByteArray(1)

        fun open(file: File): LenientZipArchive {
            val raf = RandomAccessFile(file, "r")
            try {
                return parse(listOf(raf.channel, raf), raf.channel)
            } catch (t: Throwable) {
                runCatching { raf.close() }
                throw t
            }
        }

        fun open(pfd: ParcelFileDescriptor): LenientZipArchive {
            val fis = FileInputStream(pfd.fileDescriptor)
            try {
                return parse(listOf(fis.channel, fis, pfd), fis.channel)
            } catch (t: Throwable) {
                runCatching { fis.close() }
                throw t
            }
        }

        private fun parse(closeables: List<Closeable>, ch: FileChannel): LenientZipArchive {
            val fileSize = ch.size()
            if (fileSize < 22L) throw ZipException("File too small to be a ZIP archive")

            val searchLen = minOf(fileSize, 65557L).toInt()
            val tailStart = fileSize - searchLen
            val tail = ByteArray(searchLen)
            if (readFully(ch, tail, tailStart) < 22) throw ZipException("Truncated ZIP tail")
            val tailBuf = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)

            var eocdInTail = -1
            for (i in searchLen - 22 downTo 0) {
                if (tail[i] == 0x50.toByte() && tailBuf.getInt(i) == SIG_EOCD) {
                    val commentLen = tailBuf.getShort(i + 20).toInt() and 0xFFFF
                    if (i + 22 + commentLen <= searchLen) {
                        eocdInTail = i
                        break
                    }
                }
            }
            if (eocdInTail < 0) throw ZipException("End of Central Directory not found")

            val eocdOffset = tailStart + eocdInTail
            var totalEntries = (tailBuf.getShort(eocdInTail + 10).toInt() and 0xFFFF).toLong()
            var cdSize = tailBuf.getInt(eocdInTail + 12).toLong() and 0xFFFFFFFFL
            var cdOffset = tailBuf.getInt(eocdInTail + 16).toLong() and 0xFFFFFFFFL

            // Handle ZIP64 archives (or ZIPs using ZIP64 markers)
            if ((totalEntries == 0xFFFFL || cdSize == 0xFFFFFFFFL || cdOffset == 0xFFFFFFFFL) && eocdOffset >= 20L) {
                val loc = ByteArray(20)
                if (readFully(ch, loc, eocdOffset - 20L) == 20) {
                    val locBuf = ByteBuffer.wrap(loc).order(ByteOrder.LITTLE_ENDIAN)
                    if (locBuf.int == SIG_ZIP64_LOCATOR) {
                        val z64Offset = locBuf.getLong(8)
                        if (z64Offset >= 0L && z64Offset + 56L <= fileSize) {
                            val z64 = ByteArray(56)
                            if (readFully(ch, z64, z64Offset) == 56) {
                                val z64Buf = ByteBuffer.wrap(z64).order(ByteOrder.LITTLE_ENDIAN)
                                if (z64Buf.int == SIG_ZIP64_EOCD) {
                                    totalEntries = z64Buf.getLong(32)
                                    cdSize = z64Buf.getLong(40)
                                    cdOffset = z64Buf.getLong(48)
                                }
                            }
                        }
                    }
                }
            }

            if (cdSize < 0L || cdSize > MAX_CD_BYTES || cdOffset < 0L || cdOffset + cdSize > fileSize) {
                throw ZipException("Invalid Central Directory bounds")
            }

            val cdBytes = ByteArray(cdSize.toInt())
            val cdRead = readFully(ch, cdBytes, cdOffset)
            if (cdRead < cdBytes.size) throw ZipException("Truncated Central Directory")
            val cdBuf = ByteBuffer.wrap(cdBytes).order(ByteOrder.LITTLE_ENDIAN)

            val byName = HashMap<String, InternalEntry>(
                ((totalEntries.coerceIn(16L, 100_000L).toInt()) * 4) / 3 + 1
            )
            var pos = 0
            val end = cdBytes.size
            while (pos + 46 <= end) {
                if (cdBuf.getInt(pos) != SIG_CDH) break
                val method = cdBuf.getShort(pos + 10).toInt() and 0xFFFF
                var compSize = cdBuf.getInt(pos + 20).toLong() and 0xFFFFFFFFL
                var uncompSize = cdBuf.getInt(pos + 24).toLong() and 0xFFFFFFFFL
                val nameLen = cdBuf.getShort(pos + 28).toInt() and 0xFFFF
                val extraLen = cdBuf.getShort(pos + 30).toInt() and 0xFFFF
                val commentLen = cdBuf.getShort(pos + 32).toInt() and 0xFFFF
                var localOffset = cdBuf.getInt(pos + 42).toLong() and 0xFFFFFFFFL

                val nameStart = pos + 46
                val extraStart = nameStart + nameLen
                val nextPos = extraStart + extraLen + commentLen
                if (nextPos > end) break

                // Parse ZIP64 extra field if any size/offset sentinel is 0xFFFFFFFF
                if (uncompSize == 0xFFFFFFFFL || compSize == 0xFFFFFFFFL || localOffset == 0xFFFFFFFFL) {
                    var ep = extraStart
                    val extraEnd = extraStart + extraLen
                    while (ep + 4 <= extraEnd) {
                        val headerId = cdBuf.getShort(ep).toInt() and 0xFFFF
                        val dataSize = cdBuf.getShort(ep + 2).toInt() and 0xFFFF
                        val fieldStart = ep + 4
                        val fieldEnd = (fieldStart + dataSize).coerceAtMost(extraEnd)
                        if (headerId == 0x0001) {
                            var fp = fieldStart
                            if (uncompSize == 0xFFFFFFFFL && fp + 8 <= fieldEnd) {
                                uncompSize = cdBuf.getLong(fp); fp += 8
                            }
                            if (compSize == 0xFFFFFFFFL && fp + 8 <= fieldEnd) {
                                compSize = cdBuf.getLong(fp); fp += 8
                            }
                            if (localOffset == 0xFFFFFFFFL && fp + 8 <= fieldEnd) {
                                localOffset = cdBuf.getLong(fp)
                            }
                            break
                        }
                        ep = fieldEnd
                    }
                }

                val name = String(cdBytes, nameStart, nameLen, Charsets.UTF_8)
                val isDir = name.endsWith('/')
                val entry = InternalEntry(name, method, compSize, uncompSize, localOffset, isDir)
                val prev = byName[name]
                // Deduplicate keeping the latest non-empty entry (or latest entry if all empty)
                if (prev == null || entry.uncompressedSize > 0L || prev.uncompressedSize == 0L) {
                    byName[name] = entry
                }
                pos = nextPos
            }

            if (byName.isEmpty()) throw ZipException("ZIP archive contains no readable entries")

            val entryList = ArrayList<ZipArchive.ArchiveEntry>(byName.size)
            for (ie in byName.values) {
                entryList.add(ZipArchive.ArchiveEntry(ie.name, ie.uncompressedSize, ie.isDirectory))
            }
            return LenientZipArchive(closeables, ch, fileSize, entryList, byName)
        }

        private fun readFully(ch: FileChannel, dst: ByteArray, offset: Long, len: Int = dst.size): Int {
            val bb = ByteBuffer.wrap(dst, 0, len)
            var pos = offset
            var total = 0
            while (bb.hasRemaining()) {
                val n = ch.read(bb, pos)
                if (n <= 0) break
                pos += n
                total += n
            }
            return total
        }
    }
}
