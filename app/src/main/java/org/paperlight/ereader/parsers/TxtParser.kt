package org.paperlight.ereader.parsers

import org.paperlight.ereader.data.SearchHit
import org.paperlight.ereader.data.TocItem
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset

/**
 * Streaming TXT parser using byte-offset chapter chunks so even a 50 MB text file
 * opens instantaneously on a 2 GB RAM device without loading the whole file into memory.
 */
class TxtParser(private val file: File) : BookParser {

    private data class Slice(val title: String, val startByte: Long, val endByte: Long)

    private val slices = ArrayList<Slice>()
    private val tocList = ArrayList<TocItem>()
    private var charset: Charset = Charsets.UTF_8

    override var title: String? = file.nameWithoutExtension.replace('_', ' ').trim()
        private set
    override var author: String? = null
        private set
    override val chapterCount: Int
        get() = slices.size.coerceAtLeast(1)
    override val toc: List<TocItem>
        get() = tocList
    override val totalApproxChars: Long
        get() = file.length().coerceAtLeast(1L)

    override fun open() {
        val len = file.length()
        if (len <= 0L) {
            slices.add(Slice("Empty", 0L, 0L))
            tocList.add(TocItem("Empty", 0))
            return
        }
        detectCharset()

        // Fast chunk indexing: ~48 KB slices aligned to paragraph breaks
        val chunkTarget = 48L * 1024L
        if (len <= chunkTarget * 2) {
            slices.add(Slice(title ?: "Text", 0L, len))
            tocList.add(TocItem(title ?: "Full Text", 0))
            return
        }

        val isUtf16 = (charset == Charsets.UTF_16LE || charset == Charsets.UTF_16BE)
        RandomAccessFile(file, "r").use { raf ->
            var start = 0L
            var partIdx = 1
            val probe = ByteArray(2048)
            while (start < len) {
                var end = (start + chunkTarget).coerceAtMost(len)
                if (isUtf16 && end < len && (end and 1L) != 0L) end -= 1L
                if (end < len) {
                    raf.seek(end)
                    val read = raf.read(probe)
                    var advance = 0
                    if (isUtf16) {
                        val b0 = if (charset == Charsets.UTF_16LE) 0x0A.toByte() else 0x00.toByte()
                        val b1 = if (charset == Charsets.UTF_16LE) 0x00.toByte() else 0x0A.toByte()
                        var i = 0
                        while (i + 1 < read) {
                            if (probe[i] == b0 && probe[i + 1] == b1) {
                                advance = i + 2
                                break
                            }
                            i += 2
                        }
                    } else {
                        var foundNl = false
                        for (i in 0 until read) {
                            if (probe[i] == '\n'.code.toByte()) {
                                advance = i + 1
                                foundNl = true
                                break
                            }
                        }
                        if (!foundNl && charset == Charsets.UTF_8) {
                            // Never split in the middle of a UTF-8 multi-byte character
                            while (advance < read && (probe[advance].toInt() and 0xC0) == 0x80) {
                                advance++
                            }
                        }
                    }
                    end = (end + advance).coerceAtMost(len)
                }
                val label = "Part $partIdx"
                slices.add(Slice(label, start, end))
                tocList.add(TocItem(label, partIdx - 1))
                start = end
                partIdx++
            }
        }
    }

    override fun readCoverBytes(): ByteArray? = null

    override fun readChapter(index: Int): ChapterData {
        val safeIdx = index.coerceIn(0, slices.lastIndex.coerceAtLeast(0))
        val slice = slices.getOrNull(safeIdx) ?: return ChapterData(0, title ?: "Text", "")
        val count = (slice.endByte - slice.startByte).toInt().coerceAtLeast(0)
        val buf = ByteArray(count)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(slice.startByte)
            raf.readFully(buf)
        }
        val text = String(buf, charset).removePrefix("\uFEFF")
        val html = plainTextToHtml(text)
        return ChapterData(safeIdx, slice.title, html)
    }

    override fun chapterTitle(index: Int): String =
        slices.getOrNull(index)?.title ?: title ?: "Text"

    override fun estimateProgress(chapterIndex: Int, charOffset: Int, chapterCharLength: Int): Float {
        val total = file.length().coerceAtLeast(1L)
        val s = slices.getOrNull(chapterIndex) ?: return 0f
        val frac = if (chapterCharLength > 0) (charOffset.toFloat() / chapterCharLength).coerceIn(0f, 1f) else 0f
        val pos = s.startByte + ((s.endByte - s.startByte) * frac)
        return (pos / total.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    override fun seekPositionForProgress(fraction: Float): Pair<Int, Float> {
        val f = fraction.coerceIn(0f, 1f)
        if (slices.isEmpty()) return 0 to 0f
        if (f <= 0f) return 0 to 0f
        if (f >= 1f) return slices.lastIndex to 1f
        val total = file.length().coerceAtLeast(1L)
        val targetByte = f * total.toDouble()
        for (i in slices.indices) {
            val s = slices[i]
            if (targetByte < s.endByte || i == slices.lastIndex) {
                val len = (s.endByte - s.startByte).coerceAtLeast(1L)
                val inCh = ((targetByte - s.startByte) / len.toDouble()).toFloat().coerceIn(0f, 1f)
                return i to inCh
            }
        }
        return slices.lastIndex to 1f
    }

    override fun search(query: String, maxHits: Int): List<SearchHit> {
        val needle = query.trim()
        if (needle.isEmpty()) return emptyList()
        val hits = ArrayList<SearchHit>()
        var buf = ByteArray(0)
        RandomAccessFile(file, "r").use { raf ->
            for (idx in slices.indices) {
                if (hits.size >= maxHits) break
                val s = slices[idx]
                val sliceLen = (s.endByte - s.startByte).toInt().coerceAtLeast(0)
                if (buf.size < sliceLen) buf = ByteArray(sliceLen)
                raf.seek(s.startByte)
                raf.readFully(buf, 0, sliceLen)
                val text = String(buf, 0, sliceLen, charset)
                var from = 0
                while (hits.size < maxHits) {
                    val found = text.indexOf(needle, from, ignoreCase = true)
                    if (found < 0) break
                    val st = (found - 36).coerceAtLeast(0)
                    val en = (found + needle.length + 52).coerceAtMost(text.length)
                    hits.add(SearchHit(idx, found, s.title, text.substring(st, en).replace('\n', ' ').trim()))
                    from = found + needle.length.coerceAtLeast(1)
                }
            }
        }
        return hits
    }

    override fun close() {}

    private fun detectCharset() {
        val head = ByteArray(4)
        val n = RandomAccessFile(file, "r").use { it.read(head) }
        charset = when {
            n >= 2 && head[0] == 0xFF.toByte() && head[1] == 0xFE.toByte() -> Charsets.UTF_16LE
            n >= 2 && head[0] == 0xFE.toByte() && head[1] == 0xFF.toByte() -> Charsets.UTF_16BE
            n >= 3 && head[0] == 0xEF.toByte() && head[1] == 0xBB.toByte() && head[2] == 0xBF.toByte() -> Charsets.UTF_8
            else -> Charsets.UTF_8
        }
    }

    private fun plainTextToHtml(text: String): String {
        val sb = StringBuilder(text.length + 256)
        val paras = text.replace("\r\n", "\n").replace('\r', '\n').split(BLANK_LINE_REGEX)
        for (raw in paras) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            val isHeading = trimmed.length < 70 && !trimmed.contains('\n') &&
                (CHAPTER_HEADING.matches(trimmed))
            val esc = escapeHtml(trimmed).replace("\n", "<br/>")
            if (isHeading) {
                sb.append("<h2>").append(esc).append("</h2>")
            } else {
                sb.append("<p>").append(esc).append("</p>")
            }
        }
        return sb.toString()
    }

    companion object {
        private val CHAPTER_HEADING = Regex("^(chapter|part|book|prologue|epilogue)\\b.*$", RegexOption.IGNORE_CASE)
        private val BLANK_LINE_REGEX = Regex("\n\\s*\n+")

        fun escapeHtml(s: String): String = s
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
    }
}
