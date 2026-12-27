package org.paperlight.ereader.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import org.paperlight.ereader.parsers.EpubParser
import org.paperlight.ereader.parsers.ParserFactory
import org.paperlight.ereader.parsers.ZipArchive
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

object BookImporter {

    private const val STREAM_BUFFER_BYTES = 128 * 1024
    private const val PROGRESS_THROTTLE_MS = 80L
    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")

    data class DiscoveredBook(
        val name: String,
        val format: BookFormat,
        val sizeBytes: Long,
        val folderLabel: String,
        val alreadyImported: Boolean,
        val localFile: File? = null,
        val contentUri: Uri? = null
    )

    data class ScanResult(
        val items: List<DiscoveredBook>,
        val filteredOut: Int,
        val sourceLabel: String
    )

    fun importUri(
        context: Context,
        uri: Uri,
        db: BookDatabase,
        coverCache: CoverCache,
        lowRam: Boolean,
        libraryId: Long = 1L,
        knownName: String? = null,
        knownSize: Long = -1L,
        skipDuplicates: Boolean = false,
        preserveForOpen: Boolean = false
    ): Book? {
        val prepared = prepareBookFromUri(
            context, uri, coverCache, lowRam, libraryId,
            knownName = knownName, knownSize = knownSize,
            existingKeys = if (skipDuplicates) db.getAllSourceKeys() else null,
            skipDuplicates = skipDuplicates,
            preserveForOpen = preserveForOpen
        ) ?: return null
        val id = db.insertBook(prepared)
        return prepared.copy(id = id)
    }

    /** Parallel batch import for SAF URIs with single-transaction DB insert and throttled progress. */
    fun importUrisBatch(
        context: Context,
        uris: List<Uri>,
        db: BookDatabase,
        coverCache: CoverCache,
        lowRam: Boolean,
        libraryId: Long = 1L,
        preserveSingleForOpen: Boolean = false,
        onProgress: ((done: Int, total: Int) -> Unit)? = null
    ): List<Book> {
        if (uris.isEmpty()) return emptyList()
        if (uris.size == 1) {
            onProgress?.invoke(1, 1)
            val single = importUri(
                context, uris[0], db, coverCache, lowRam, libraryId,
                skipDuplicates = false, preserveForOpen = preserveSingleForOpen
            )
            return if (single != null) listOf(single) else emptyList()
        }

        val workerCount = workerPoolSize(lowRam, uris.size)
        val pool = Executors.newFixedThreadPool(workerCount)
        val done = AtomicInteger(0)
        val lastUiMs = AtomicLong(0L)
        val total = uris.size
        val prepared = ArrayList<Book>(total)
        try {
            val futures = uris.map { u ->
                pool.submit<Book?> {
                    val book = try {
                        prepareBookFromUri(
                            context, u, coverCache, lowRam, libraryId,
                            knownName = null, knownSize = -1L,
                            existingKeys = null, skipDuplicates = false,
                            preserveForOpen = false
                        )
                    } catch (_: Throwable) {
                        null
                    }
                    reportThrottledProgress(done.incrementAndGet(), total, lastUiMs) { d, t ->
                        onProgress?.invoke(d, t)
                    }
                    book
                }
            }
            for (f in futures) {
                try {
                    f.get()?.let { prepared.add(it) }
                } catch (_: Throwable) {}
            }
        } finally {
            pool.shutdown()
        }
        return db.insertBooksBatch(prepared)
    }

    private fun prepareBookFromUri(
        context: Context,
        uri: Uri,
        coverCache: CoverCache,
        lowRam: Boolean,
        libraryId: Long,
        knownName: String?,
        knownSize: Long,
        existingKeys: Set<String>?,
        skipDuplicates: Boolean,
        preserveForOpen: Boolean
    ): Book? {
        val nameAndSize = if (knownName != null && knownSize >= 0L) {
            knownName to knownSize
        } else {
            val queried = queryDisplayNameAndSize(context, uri)
            val name = knownName ?: queried.first ?: "Book_${System.currentTimeMillis()}"
            val size = if (knownSize >= 0L) knownSize else queried.second
            name to size
        }
        val displayName = nameAndSize.first
        val queriedSize = nameAndSize.second

        val ext = displayName.substringAfterLast('.', "").lowercase()
        val format = BookFormat.fromExtension(ext) ?: inferFormatFromMime(context.contentResolver.getType(uri))
            ?: return null

        // Check duplicate BEFORE opening/copying anything when size is already known
        if (skipDuplicates && queriedSize >= 0L && existingKeys?.contains("$displayName|$queriedSize") == true) {
            return null
        }

        // ZERO-COPY: prefer direct filesystem path, otherwise store persistable content:// URI.
        val directFile = BookSource.tryResolveDirectFile(uri)
        val storedRef: String
        val tempForMeta: File?
        val isTempFile: Boolean
        val finalSize: Long
        var directPfd: ParcelFileDescriptor? = null

        if (directFile != null) {
            storedRef = directFile.absolutePath
            tempForMeta = directFile
            isTempFile = false
            finalSize = directFile.length()
        } else {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Throwable) {}
            storedRef = uri.toString()

            if (format == BookFormat.PDF || format == BookFormat.EPUB || format == BookFormat.CBZ) {
                // ZERO-COPY import: open ParcelFileDescriptor directly instead of copying huge files to cache!
                val pfd = try {
                    context.contentResolver.openFileDescriptor(uri, "r")
                } catch (_: Throwable) {
                    null
                }
                if (pfd != null) {
                    directPfd = pfd
                    tempForMeta = null
                    isTempFile = false
                    finalSize = if (queriedSize >= 0L) queriedSize else pfd.statSize.coerceAtLeast(0L)
                } else {
                    val probe = copyUriToProbeFile(context, uri, format) ?: return null
                    tempForMeta = probe
                    isTempFile = true
                    finalSize = probe.length()
                }
            } else {
                val probe = copyUriToProbeFile(context, uri, format) ?: return null
                tempForMeta = probe
                isTempFile = true
                finalSize = probe.length()
            }
        }

        val effectiveKey = "$displayName|$finalSize"
        if (skipDuplicates && existingKeys?.contains(effectiveKey) == true) {
            runCatching { directPfd?.close() }
            if (isTempFile) runCatching { tempForMeta?.delete() }
            return null
        }

        val safeBase = sha1Short(storedRef + "_" + finalSize)
        val fallbackTitle = displayName.substringBeforeLast('.').replace('_', ' ').trim().ifEmpty { "Untitled" }
        var title = fallbackTitle
        var author = "Unknown Author"
        var coverPath: String? = null
        var chapterCount = 1

        try {
            val meta = if (directPfd != null) {
                when (format) {
                    BookFormat.PDF -> extractPdfMetadataFromPfd(directPfd, safeBase, coverCache, lowRam)
                    BookFormat.EPUB -> extractEpubMetadataFromPfd(directPfd, safeBase, coverCache)
                    BookFormat.CBZ -> extractCbzMetadataFromPfd(directPfd, safeBase, coverCache)
                    else -> null
                }
            } else if (tempForMeta != null) {
                extractMetadata(tempForMeta, format, safeBase, coverCache, lowRam)
            } else null
            meta?.let {
                it.title?.let { t -> title = t }
                it.author?.let { a -> author = a }
                coverPath = it.coverPath
                chapterCount = it.chapterCount
            }
            // If direct FD was non-seekable (e.g. cloud pipe) for EPUB/CBZ, fall back cleanly to probe copy
            if (meta == null && directPfd != null && (format == BookFormat.EPUB || format == BookFormat.CBZ)) {
                runCatching { directPfd?.close() }
                directPfd = null
                val probe = copyUriToProbeFile(context, uri, format)
                if (probe != null) {
                    try {
                        val fbMeta = extractMetadata(probe, format, safeBase, coverCache, lowRam)
                        fbMeta.title?.let { t -> title = t }
                        fbMeta.author?.let { a -> author = a }
                        coverPath = fbMeta.coverPath
                        chapterCount = fbMeta.chapterCount
                    } finally {
                        if (preserveForOpen) moveProbeToActiveBook(context, probe, format, storedRef)
                        else runCatching { probe.delete() }
                    }
                }
            }
        } finally {
            runCatching { directPfd?.close() }
            if (isTempFile && tempForMeta != null) {
                if (preserveForOpen) {
                    // Reuse the already-copied probe file as active_book so opening skips a 2nd copy!
                    moveProbeToActiveBook(context, tempForMeta, format, storedRef)
                } else {
                    runCatching { tempForMeta.delete() }
                }
            }
        }

        return Book(
            libraryId = libraryId,
            title = title,
            author = author,
            format = format,
            filePath = storedRef,
            coverPath = coverPath,
            fileSizeBytes = finalSize,
            chapterCount = chapterCount,
            addedAt = System.currentTimeMillis(),
            lastReadAt = 0L,
            sourceKey = effectiveKey
        )
    }

    private fun copyUriToProbeFile(context: Context, uri: Uri, format: BookFormat): File? {
        val tmpDir = File(context.cacheDir, "import_probe").apply { mkdirs() }
        val probe = File(tmpDir, "probe_${Thread.currentThread().id}_${System.nanoTime()}.${format.name.lowercase()}")
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(probe).use { output ->
                    val buf = ByteArray(STREAM_BUFFER_BYTES)
                    var read: Int
                    while (input.read(buf).also { read = it } != -1) {
                        output.write(buf, 0, read)
                    }
                }
            } ?: run {
                probe.delete()
                return null
            }
            if (probe.exists() && probe.length() > 0L) probe else {
                probe.delete()
                null
            }
        } catch (_: Throwable) {
            runCatching { probe.delete() }
            null
        }
    }

    private fun moveProbeToActiveBook(context: Context, probe: File, format: BookFormat, storedRef: String) {
        try {
            val activeDir = File(context.cacheDir, "active_book").apply { mkdirs() }
            activeDir.listFiles()?.forEach { runCatching { it.delete() } }
            val target = File(activeDir, "current.${format.name.lowercase()}")
            if (probe.renameTo(target)) {
                runCatching { File(activeDir, "current.src").writeText(storedRef, Charsets.UTF_8) }
            } else {
                runCatching { probe.delete() }
            }
        } catch (_: Throwable) {
            runCatching { probe.delete() }
        }
    }

    private data class ExtractedMeta(
        val title: String?,
        val author: String?,
        val coverPath: String?,
        val chapterCount: Int
    )

    private fun extractPdfMetadataFromPfd(
        pfd: ParcelFileDescriptor,
        safeBase: String,
        coverCache: CoverCache,
        lowRam: Boolean
    ): ExtractedMeta {
        var coverPath: String? = null
        var chapterCount = 1
        try {
            PdfRenderer(pfd).use { renderer ->
                chapterCount = renderer.pageCount.coerceAtLeast(1)
                if (renderer.pageCount > 0) {
                    val page = renderer.openPage(0)
                    try {
                        val targetW = 300
                        val targetH = ((page.height.toFloat() / page.width.coerceAtLeast(1)) * targetW)
                            .toInt().coerceIn(200, 520)
                        // PdfRenderer strictly requires ARGB_8888 (RGB_565 throws IllegalArgumentException)
                        val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                        try {
                            bmp.eraseColor(Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            coverPath = coverCache.saveCoverBitmap(safeBase, bmp)
                        } finally {
                            bmp.recycle()
                        }
                    } finally {
                        page.close()
                    }
                }
            }
        } catch (_: Throwable) {}
        return ExtractedMeta(null, null, coverPath, chapterCount)
    }

    private fun extractEpubMetadataFromPfd(
        pfd: ParcelFileDescriptor,
        safeBase: String,
        coverCache: CoverCache
    ): ExtractedMeta? {
        return try {
            EpubParser(pfd).use { parser ->
                parser.open()
                val coverPath = parser.readCoverBytes()?.let { bytes ->
                    coverCache.saveCoverBytes(safeBase, bytes)
                }
                ExtractedMeta(
                    title = parser.title?.takeIf { it.isNotBlank() },
                    author = parser.author?.takeIf { it.isNotBlank() },
                    coverPath = coverPath,
                    chapterCount = parser.chapterCount.coerceAtLeast(1)
                )
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun extractCbzMetadataFromPfd(
        pfd: ParcelFileDescriptor,
        safeBase: String,
        coverCache: CoverCache
    ): ExtractedMeta? {
        return try {
            ZipArchive.open(pfd).use { archive ->
                extractCbzMetadataFromArchive(archive, safeBase, coverCache)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun extractCbzMetadataFromArchive(
        archive: ZipArchive,
        safeBase: String,
        coverCache: CoverCache
    ): ExtractedMeta {
        var count = 0
        var firstEntry: ZipArchive.ArchiveEntry? = null
        var firstNameLower: String? = null
        for (e in archive.listEntries()) {
            if (e.isDirectory || !isImageName(e.name)) continue
            count++
            val lower = e.name.lowercase()
            if (firstNameLower == null || lower < firstNameLower) {
                firstNameLower = lower
                firstEntry = e
            }
        }
        val coverPath = if (firstEntry != null) {
            archive.readEntryBytes(firstEntry, 16L * 1024L * 1024L)?.let { bytes ->
                coverCache.saveCoverBytes(safeBase, bytes)
            }
        } else null
        return ExtractedMeta(null, null, coverPath, count.coerceAtLeast(1))
    }

    private fun extractMetadata(
        file: File,
        format: BookFormat,
        safeBase: String,
        coverCache: CoverCache,
        lowRam: Boolean
    ): ExtractedMeta {
        var title: String? = null
        var author: String? = null
        var coverPath: String? = null
        var chapterCount = 1
        when (format) {
            BookFormat.PDF -> {
                try {
                    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                        val meta = extractPdfMetadataFromPfd(pfd, safeBase, coverCache, lowRam)
                        coverPath = meta.coverPath
                        chapterCount = meta.chapterCount
                    }
                } catch (_: Throwable) {}
            }
            BookFormat.CBZ -> {
                try {
                    ZipArchive.open(file).use { archive ->
                        val meta = extractCbzMetadataFromArchive(archive, safeBase, coverCache)
                        coverPath = meta.coverPath
                        chapterCount = meta.chapterCount
                    }
                } catch (_: Throwable) {}
            }
            else -> {
                try {
                    ParserFactory.create(format, file).use { parser ->
                        parser.open()
                        parser.title?.takeIf { it.isNotBlank() }?.let { title = it }
                        parser.author?.takeIf { it.isNotBlank() }?.let { author = it }
                        chapterCount = parser.chapterCount.coerceAtLeast(1)
                        parser.readCoverBytes()?.let { bytes ->
                            coverPath = coverCache.saveCoverBytes(safeBase, bytes)
                        }
                    }
                } catch (_: Throwable) {}
            }
        }
        return ExtractedMeta(title, author, coverPath, chapterCount)
    }

    /**
     * Registers a local filesystem File directly by path (ZERO-COPY — saves storage!).
     * Only a tiny downsampled cover thumbnail is saved in files/covers/.
     */
    fun importLocalFile(
        context: Context,
        srcFile: File,
        db: BookDatabase,
        coverCache: CoverCache,
        lowRam: Boolean,
        libraryId: Long = 1L,
        skipDuplicates: Boolean = true
    ): Book? {
        val prepared = prepareBookFromLocalFile(
            srcFile, coverCache, lowRam, libraryId,
            existingKeys = if (skipDuplicates) db.getAllSourceKeys() else null,
            skipDuplicates = skipDuplicates
        ) ?: return null
        val id = db.insertBook(prepared)
        return prepared.copy(id = id)
    }

    private fun prepareBookFromLocalFile(
        srcFile: File,
        coverCache: CoverCache,
        lowRam: Boolean,
        libraryId: Long,
        existingKeys: Set<String>?,
        skipDuplicates: Boolean
    ): Book? {
        if (!srcFile.exists() || !srcFile.isFile || !srcFile.canRead()) return null
        val displayName = srcFile.name
        val ext = displayName.substringAfterLast('.', "").lowercase()
        val format = BookFormat.fromExtension(ext) ?: return null
        val fileSize = srcFile.length()
        val sourceKey = "$displayName|$fileSize"
        if (skipDuplicates && existingKeys?.contains(sourceKey) == true) return null

        val safeBase = sha1Short(srcFile.absolutePath + "_" + fileSize)
        val fallbackTitle = displayName.substringBeforeLast('.').replace('_', ' ').trim().ifEmpty { "Untitled" }
        var title = fallbackTitle
        var author = "Unknown Author"
        val meta = extractMetadata(srcFile, format, safeBase, coverCache, lowRam)
        meta.title?.let { title = it }
        meta.author?.let { author = it }

        return Book(
            libraryId = libraryId,
            title = title,
            author = author,
            format = format,
            filePath = srcFile.absolutePath,
            coverPath = meta.coverPath,
            fileSizeBytes = fileSize,
            chapterCount = meta.chapterCount,
            addedAt = System.currentTimeMillis(),
            lastReadAt = 0L,
            sourceKey = sourceKey
        )
    }

    /** Fast scan-only pass for a SAF folder tree (copies nothing until user picks items to import). */
    fun scanFolderTree(
        context: Context,
        treeUri: Uri,
        db: BookDatabase,
        filter: ImportFilter
    ): ScanResult {
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val folderName = queryTreeDisplayName(context, treeUri, rootDocId)
            ?: rootDocId.substringAfterLast(':').substringAfterLast('/').ifEmpty { "Folder" }
        val excludedKw = filter.excludedFolderKeywords.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val minBytes = filter.minSizeKb * 1024L
        val maxBytes = if (filter.maxSizeMb > 0L) filter.maxSizeMb * 1024L * 1024L else Long.MAX_VALUE

        // Single query for O(1) duplicate detection instead of N+1 SQLite queries per file
        val existingKeys = db.getAllSourceKeys()
        val items = ArrayList<DiscoveredBook>()
        var filteredOut = 0
        val stack = ArrayDeque<Triple<String, Int, String>>() // (docId, depth, relLabel)
        stack.addLast(Triple(rootDocId, 0, folderName))
        val visited = HashSet<String>()
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE
        )

        while (stack.isNotEmpty() && items.size < 1200) {
            val (dirId, depth, label) = stack.removeLast()
            if (!visited.add(dirId)) continue
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirId)
            try {
                context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                    while (c.moveToNext() && items.size < 1200) {
                        val docId = c.getString(0) ?: continue
                        val name = c.getString(1) ?: continue
                        val mime = c.getString(2) ?: ""
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (!filter.includeSubfolders) continue
                            if (filter.maxDepth > 0 && depth >= filter.maxDepth) continue
                            if (filter.excludeHidden && name.startsWith(".")) continue
                            val lowerDir = name.lowercase()
                            if (excludedKw.any { lowerDir == it || lowerDir.contains(it) }) continue
                            stack.addLast(Triple(docId, depth + 1, "$label/$name"))
                        } else {
                            val ext = name.substringAfterLast('.', "").lowercase()
                            val fmt = BookFormat.fromExtension(ext) ?: inferFormatFromMime(mime) ?: continue
                            val size = if (c.isNull(3)) -1L else c.getLong(3)
                            if (fmt !in filter.formats || (size >= 0L && (size < minBytes || size > maxBytes))) {
                                filteredOut++
                                continue
                            }
                            val exists = size >= 0L && existingKeys.contains("$name|$size")
                            if (exists && filter.skipDuplicates) {
                                filteredOut++
                                continue
                            }
                            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                            items.add(DiscoveredBook(name, fmt, size.coerceAtLeast(0L), label, exists, contentUri = docUri))
                        }
                    }
                }
            } catch (_: Throwable) {}
        }
        items.sortWith(compareBy({ it.alreadyImported }, { it.folderLabel.lowercase() }, { it.name.lowercase() }))
        return ScanResult(items, filteredOut, folderName)
    }

    /** Fast scan-only pass across whole device storage (+ SD cards) without copying anything yet. */
    fun scanWholeDevice(
        context: Context,
        db: BookDatabase,
        filter: ImportFilter
    ): ScanResult {
        val roots = LinkedHashSet<File>()
        @Suppress("DEPRECATION")
        val primary = android.os.Environment.getExternalStorageDirectory()
        if (primary != null && primary.exists() && primary.canRead()) roots.add(primary)
        context.getExternalFilesDirs(null)?.forEach { extDir ->
            if (extDir != null) {
                val path = extDir.absolutePath
                val marker = path.indexOf("/Android/")
                if (marker > 0) {
                    val volRoot = File(path.substring(0, marker))
                    if (volRoot.exists() && volRoot.canRead()) roots.add(volRoot)
                }
            }
        }
        val excludedKw = filter.excludedFolderKeywords.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val minBytes = filter.minSizeKb * 1024L
        val maxBytes = if (filter.maxSizeMb > 0L) filter.maxSizeMb * 1024L * 1024L else Long.MAX_VALUE
        val ownFilesPath = context.filesDir.absolutePath
        val primaryPrefix = primary?.absolutePath ?: ""
        // Single query for O(1) duplicate detection across the entire device scan
        val existingKeys = db.getAllSourceKeys()

        val items = ArrayList<DiscoveredBook>()
        var filteredOut = 0
        val stack = ArrayDeque<Pair<File, Int>>()
        for (r in roots) stack.addLast(r to 0)
        val visited = HashSet<String>()

        while (stack.isNotEmpty() && items.size < 1500) {
            val (dir, depth) = stack.removeLast()
            val absPath = dir.absolutePath
            if (absPath.startsWith(ownFilesPath)) continue
            val canon = try { dir.canonicalPath } catch (_: Throwable) { absPath }
            if (!visited.add(canon) || canon.startsWith(ownFilesPath)) continue

            val children = try { dir.listFiles() } catch (_: Throwable) { null } ?: continue
            for (child in children) {
                if (items.size >= 1500) break
                val name = child.name
                if (child.isDirectory) {
                    if (!filter.includeSubfolders) continue
                    if (filter.maxDepth > 0 && depth >= filter.maxDepth) continue
                    if (filter.excludeHidden && name.startsWith(".")) continue
                    val lowerDir = name.lowercase()
                    if (excludedKw.any { lowerDir == it || lowerDir.contains(it) }) continue
                    stack.addLast(child to (depth + 1))
                } else {
                    // Check extension BEFORE stat()/length() to skip thousands of non-book files instantly
                    val ext = name.substringAfterLast('.', "").lowercase()
                    val fmt = BookFormat.fromExtension(ext) ?: continue
                    if (fmt !in filter.formats) {
                        filteredOut++
                        continue
                    }
                    if (!child.isFile) continue
                    val size = child.length()
                    if (size < minBytes || size > maxBytes) {
                        filteredOut++
                        continue
                    }
                    val exists = existingKeys.contains("$name|$size")
                    if (exists && filter.skipDuplicates) {
                        filteredOut++
                        continue
                    }
                    val relFolder = child.parentFile?.absolutePath
                        ?.let { if (primaryPrefix.isNotEmpty() && it.startsWith(primaryPrefix)) it.substring(primaryPrefix.length) else it }
                        ?.trimStart('/')
                        ?.ifEmpty { "Internal Storage" } ?: "Storage"
                    items.add(DiscoveredBook(name, fmt, size, relFolder, exists, localFile = child))
                }
            }
        }
        items.sortWith(compareBy({ it.alreadyImported }, { it.folderLabel.lowercase() }, { it.name.lowercase() }))
        return ScanResult(items, filteredOut, "Whole Device")
    }

    /**
     * Imports the selected DiscoveredBook entries in parallel (metadata + cover extraction)
     * and inserts them into SQLite in a single transaction, with throttled UI progress updates.
     */
    fun importDiscovered(
        context: Context,
        selected: List<DiscoveredBook>,
        db: BookDatabase,
        coverCache: CoverCache,
        lowRam: Boolean,
        libraryId: Long,
        onProgress: ((done: Int, total: Int, name: String) -> Unit)? = null
    ): Int {
        if (selected.isEmpty()) return 0
        val total = selected.size
        val workerCount = workerPoolSize(lowRam, total)
        val pool = Executors.newFixedThreadPool(workerCount)
        val done = AtomicInteger(0)
        val lastUiMs = AtomicLong(0L)
        val prepared = ArrayList<Book>(total)
        try {
            val futures: List<Future<Book?>> = selected.map { item ->
                pool.submit<Book?> {
                    val book = try {
                        when {
                            item.localFile != null -> prepareBookFromLocalFile(
                                item.localFile, coverCache, lowRam, libraryId,
                                existingKeys = null, skipDuplicates = false
                            )
                            item.contentUri != null -> prepareBookFromUri(
                                context, item.contentUri, coverCache, lowRam, libraryId,
                                knownName = item.name, knownSize = item.sizeBytes,
                                existingKeys = null, skipDuplicates = false,
                                preserveForOpen = false
                            )
                            else -> null
                        }
                    } catch (_: Throwable) {
                        null
                    }
                    reportThrottledProgress(done.incrementAndGet(), total, lastUiMs) { d, t ->
                        onProgress?.invoke(d, t, item.name)
                    }
                    book
                }
            }
            for (f in futures) {
                try {
                    f.get()?.let { prepared.add(it) }
                } catch (_: Throwable) {}
            }
        } finally {
            pool.shutdown()
        }
        return db.insertBooksBatch(prepared).size
    }

    private fun workerPoolSize(lowRam: Boolean, itemCount: Int): Int {
        if (itemCount <= 1) return 1
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
        val cap = if (lowRam) 2 else cores.coerceIn(2, 4)
        return cap.coerceAtMost(itemCount)
    }

    private inline fun reportThrottledProgress(
        done: Int,
        total: Int,
        lastUiMs: AtomicLong,
        emit: (Int, Int) -> Unit
    ) {
        val now = System.currentTimeMillis()
        val prev = lastUiMs.get()
        if (done == 1 || done >= total || now - prev >= PROGRESS_THROTTLE_MS) {
            if (done >= total || lastUiMs.compareAndSet(prev, now)) {
                emit(done, total)
            }
        }
    }

    /** Creates a clean original sample book so users can immediately test both text engines. */
    fun createSampleBook(context: Context, db: BookDatabase, libraryId: Long = 1L): Book {
        val booksDir = File(context.filesDir, "books").apply { mkdirs() }
        val file = File(booksDir, "paperlight_welcome.md")
        val content = """
# Welcome to Paperlight eReader

*An ultra-lightweight, open-source offline ebook reader built for speed and low memory usage.*

---

## Why This Reader Feels Instant

Many modern Android readers bundle a full **Chromium WebView**, heavy image pipelines, cloud SDKs, analytics, and ad frameworks. On phones with limited RAM, spawning those runtimes immediately consumes 120–250 MB of memory and triggers constant garbage-collection pauses.

Paperlight eReader takes a completely different path:

- **Zero WebView by default** — text renders directly onto a native Android `Canvas` using sliced `StaticLayout` objects.
- **Lazy per-chapter loading** — only the active chapter is parsed into memory, even for massive books.
- **Zero ads, zero trackers, zero Google Play Services** — the `INTERNET` permission is not even requested.
- **Two text engines** — use **Modern Rich** (default native Canvas engine) or switch to optional **Browser WebView (Fallback)** in Settings or the reader typography sheet.

> "Simplicity is about subtracting the obvious and adding the meaningful." — John Maeda

## Chapter 2: Exploring Typography & Themes

Tap the **center** of the screen to reveal the clean reader controls. From there you can:

1. Switch between **Paper**, **Warm Cream**, **Sepia**, **Slate Dark**, **AMOLED**, and **Nord** themes.
2. Adjust **font family** (including importing your own `.ttf` or `.otf` font), size, line spacing, margins, and justification.
3. Toggle **Paginated** vs **Continuous Scroll**, **Auto-Scroll**, or **Volume Key** page turning.
4. Jump to any chapter via the **Table of Contents**, add **Bookmarks**, **Favorite** books, or **Search** inside the book.

Drag vertically along the **left edge** of the page to quickly dim or brighten the screen without leaving your book.

## Chapter 3: Libraries, Folders & History

- Tap **+ New** in the library chip row to create separate libraries (e.g. *Sci-Fi*, *Study*, *Manga*).
- Choose **Import Folder** from the **+ Add** button to scan an entire folder and its subfolders recursively.
- Long-press any library chip to **Rescan Folder**, **Rename**, or **Delete**.
- Toggle the **History** tab on or off anytime inside **Settings -> Library & Layout**.

---

Happy reading. Import any `.epub`, `.txt`, `.md`, `.fb2`, `.pdf`, or `.cbz` file or folder from your bookshelf.
        """.trimIndent()
        file.writeText(content, Charsets.UTF_8)

        val book = Book(
            libraryId = libraryId,
            title = "Welcome to Paperlight eReader",
            author = "Paperlight eReader Guide",
            format = BookFormat.MD,
            filePath = file.absolutePath,
            fileSizeBytes = file.length(),
            chapterCount = 3,
            addedAt = System.currentTimeMillis(),
            sourceKey = "paperlight_welcome.md|${file.length()}"
        )
        val id = db.insertBook(book)
        return book.copy(id = id)
    }

    fun queryTreeFolderName(context: Context, treeUri: Uri): String {
        return try {
            val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
            queryTreeDisplayName(context, treeUri, rootDocId)
                ?: rootDocId.substringAfterLast(':').substringAfterLast('/').ifEmpty { "Folder Library" }
        } catch (_: Throwable) {
            "Folder Library"
        }
    }

    private fun queryTreeDisplayName(context: Context, treeUri: Uri, docId: String): String? {
        return try {
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            context.contentResolver.query(
                docUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (_: Throwable) {
            null
        }
    }

    private fun queryDisplayNameAndSize(context: Context, uri: Uri): Pair<String?, Long> {
        if (uri.scheme == "content") {
            try {
                context.contentResolver.query(
                    uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null
                )?.use { c ->
                    if (c.moveToFirst()) {
                        val name = if (c.isNull(0)) null else c.getString(0)
                        val size = if (c.isNull(1)) -1L else c.getLong(1)
                        return name to size
                    }
                }
            } catch (_: Throwable) {
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') to -1L
    }

    private fun inferFormatFromMime(mime: String?): BookFormat? = when (mime?.lowercase()) {
        "application/epub+zip" -> BookFormat.EPUB
        "application/pdf" -> BookFormat.PDF
        "application/x-cbz", "application/vnd.comicbook+zip" -> BookFormat.CBZ
        "text/markdown" -> BookFormat.MD
        "application/x-fictionbook+xml" -> BookFormat.FB2
        "text/plain" -> BookFormat.TXT
        else -> null
    }

    private fun isImageName(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in IMAGE_EXTENSIONS
    }

    private fun sha1Short(input: String): String {
        val md = MessageDigest.getInstance("SHA-1").digest(input.toByteArray(Charsets.UTF_8))
        return md.take(8).joinToString("") { "%02x".format(it) }
    }
}
