package org.paperlight.reader.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import org.paperlight.reader.parsers.ParserFactory
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

object BookImporter {

    data class FolderImportResult(val added: Int, val skipped: Int, val filteredOut: Int, val folderName: String)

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
        skipDuplicates: Boolean = false
    ): Book? {
        val booksDir = File(context.filesDir, "books").apply { mkdirs() }
        val displayName = knownName ?: queryDisplayName(context, uri) ?: "Book_${System.currentTimeMillis()}"
        val ext = displayName.substringAfterLast('.', "").lowercase()
        val format = BookFormat.fromExtension(ext) ?: inferFormatFromMime(context.contentResolver.getType(uri))
            ?: return null

        val sourceKey = if (knownSize >= 0L) "$displayName|$knownSize" else null
        if (skipDuplicates && sourceKey != null && db.existsBySourceKey(sourceKey)) {
            return null
        }

        // ZERO-COPY: prefer direct filesystem path, otherwise store persistable content:// URI.
        val directFile = BookSource.tryResolveDirectFile(uri)
        val storedRef: String
        val tempForMeta: File?
        val isTempFile: Boolean
        val finalSize: Long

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
            // Stream once to cacheDir ONLY to read title/author/cover, then delete immediately!
            val tmpDir = File(context.cacheDir, "import_probe").apply { mkdirs() }
            val probe = File(tmpDir, "probe.${format.name.lowercase()}")
            var copiedSize = knownSize.coerceAtLeast(0L)
            val ok = try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(probe).use { output ->
                        val buf = ByteArray(16 * 1024)
                        var read: Int
                        while (input.read(buf).also { read = it } != -1) {
                            output.write(buf, 0, read)
                        }
                    }
                }
                if (probe.exists() && probe.length() > 0L) {
                    copiedSize = probe.length()
                    true
                } else false
            } catch (_: Throwable) {
                false
            }
            if (!ok) {
                probe.delete()
                return null
            }
            tempForMeta = probe
            isTempFile = true
            finalSize = copiedSize
        }

        val effectiveKey = "$displayName|$finalSize"
        if (skipDuplicates && db.existsBySourceKey(effectiveKey)) {
            if (isTempFile) tempForMeta?.delete()
            return null
        }

        val safeBase = sha1Short(storedRef + "_" + finalSize)
        val fallbackTitle = displayName.substringBeforeLast('.').replace('_', ' ').trim().ifEmpty { "Untitled" }
        var title = fallbackTitle
        var author = "Unknown Author"
        var coverPath: String? = null
        var chapterCount = 1

        if (tempForMeta != null) {
            extractMetadata(tempForMeta, format, safeBase, coverCache, lowRam).let { meta ->
                meta.title?.let { title = it }
                meta.author?.let { author = it }
                coverPath = meta.coverPath
                chapterCount = meta.chapterCount
            }
            if (isTempFile) tempForMeta.delete()
        }

        val book = Book(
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
        val id = db.insertBook(book)
        return book.copy(id = id)
    }

    private data class ExtractedMeta(
        val title: String?,
        val author: String?,
        val coverPath: String?,
        val chapterCount: Int
    )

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
                        PdfRenderer(pfd).use { renderer ->
                            chapterCount = renderer.pageCount.coerceAtLeast(1)
                            if (renderer.pageCount > 0) {
                                val page = renderer.openPage(0)
                                val targetW = 300
                                val targetH = ((page.height.toFloat() / page.width.coerceAtLeast(1)) * targetW)
                                    .toInt().coerceIn(200, 520)
                                val cfg = if (lowRam) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
                                val bmp = Bitmap.createBitmap(targetW, targetH, cfg)
                                bmp.eraseColor(Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                page.close()
                                coverPath = coverCache.saveCoverBitmap(safeBase, bmp)
                                bmp.recycle()
                            }
                        }
                    }
                } catch (_: Throwable) {}
            }
            BookFormat.CBZ -> {
                try {
                    ZipFile(file).use { zf ->
                        val imgs = zf.entries().asSequence()
                            .filter { !it.isDirectory && isImageName(it.name) }
                            .sortedBy { it.name.lowercase() }
                            .toList()
                        chapterCount = imgs.size.coerceAtLeast(1)
                        val first = imgs.firstOrNull()
                        if (first != null) {
                            val bytes = zf.getInputStream(first).use { it.readBytes() }
                            coverPath = coverCache.saveCoverBytes(safeBase, bytes)
                        }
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
     * Recursively imports all supported ebooks from a Storage Access Framework folder tree URI
     * using pure Android DocumentsContract (zero DocumentFile/AndroidX bloat).
     */
    fun importFolderTree(
        context: Context,
        treeUri: Uri,
        db: BookDatabase,
        coverCache: CoverCache,
        lowRam: Boolean,
        libraryId: Long,
        filter: ImportFilter = ImportFilter(),
        onProgress: ((found: Int, currentName: String) -> Unit)? = null
    ): FolderImportResult {
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val folderName = queryTreeDisplayName(context, treeUri, rootDocId)
            ?: rootDocId.substringAfterLast(':').substringAfterLast('/').ifEmpty { "Folder Library" }

        val excludedKw = filter.excludedFolderKeywords
            .split(',')
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
        val minBytes = filter.minSizeKb * 1024L
        val maxBytes = if (filter.maxSizeMb > 0L) filter.maxSizeMb * 1024L * 1024L else Long.MAX_VALUE

        var added = 0
        var skipped = 0
        var filteredOut = 0
        var seen = 0
        val stack = ArrayDeque<Pair<String, Int>>() // (docId, depth)
        stack.addLast(rootDocId to 0)
        val visited = HashSet<String>()
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE
        )

        while (stack.isNotEmpty() && seen < 1200) {
            val (dirId, depth) = stack.removeLast()
            if (!visited.add(dirId)) continue
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirId)
            try {
                context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                    while (c.moveToNext() && seen < 1200) {
                        val docId = c.getString(0) ?: continue
                        val name = c.getString(1) ?: continue
                        val mime = c.getString(2) ?: ""
                        val size = if (c.isNull(3)) -1L else c.getLong(3)
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (!filter.includeSubfolders) continue
                            if (filter.maxDepth > 0 && depth >= filter.maxDepth) continue
                            if (filter.excludeHidden && name.startsWith(".")) continue
                            val lowerDir = name.lowercase()
                            if (excludedKw.any { lowerDir.contains(it) }) continue
                            stack.addLast(docId to (depth + 1))
                        } else {
                            val ext = name.substringAfterLast('.', "").lowercase()
                            val fmt = BookFormat.fromExtension(ext) ?: inferFormatFromMime(mime)
                            if (fmt != null) {
                                if (fmt !in filter.formats) {
                                    filteredOut++
                                    continue
                                }
                                if (size >= 0L && (size < minBytes || size > maxBytes)) {
                                    filteredOut++
                                    continue
                                }
                                seen++
                                onProgress?.invoke(seen, name)
                                val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                                val imported = importUri(
                                    context = context,
                                    uri = docUri,
                                    db = db,
                                    coverCache = coverCache,
                                    lowRam = lowRam,
                                    libraryId = libraryId,
                                    knownName = name,
                                    knownSize = size,
                                    skipDuplicates = filter.skipDuplicates
                                )
                                if (imported != null) added++ else skipped++
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }
        return FolderImportResult(added, skipped, filteredOut, folderName)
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
        if (!srcFile.exists() || !srcFile.isFile || !srcFile.canRead()) return null
        val displayName = srcFile.name
        val ext = displayName.substringAfterLast('.', "").lowercase()
        val format = BookFormat.fromExtension(ext) ?: return null
        val fileSize = srcFile.length()
        val sourceKey = "$displayName|$fileSize"
        if (skipDuplicates && db.existsBySourceKey(sourceKey)) return null

        val safeBase = sha1Short(srcFile.absolutePath + "_" + fileSize)
        val fallbackTitle = displayName.substringBeforeLast('.').replace('_', ' ').trim().ifEmpty { "Untitled" }
        var title = fallbackTitle
        var author = "Unknown Author"
        val meta = extractMetadata(srcFile, format, safeBase, coverCache, lowRam)
        meta.title?.let { title = it }
        meta.author?.let { author = it }

        val book = Book(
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
        val id = db.insertBook(book)
        return book.copy(id = id)
    }

    /**
     * Walks primary external storage (+ mounted SD cards) with the user's ImportFilter.
     * Always skips Paperlight's own app-private directory to prevent re-importing copied books.
     */
    fun importWholeDevice(
        context: Context,
        db: BookDatabase,
        coverCache: CoverCache,
        lowRam: Boolean,
        libraryId: Long,
        filter: ImportFilter,
        onProgress: ((found: Int, currentName: String) -> Unit)? = null
    ): FolderImportResult {
        val roots = LinkedHashSet<File>()
        @Suppress("DEPRECATION")
        val primary = android.os.Environment.getExternalStorageDirectory()
        if (primary != null && primary.exists() && primary.canRead()) roots.add(primary)
        // Check secondary storage / SD cards via getExternalFilesDirs path extraction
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

        val excludedKw = filter.excludedFolderKeywords
            .split(',')
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
        val minBytes = filter.minSizeKb * 1024L
        val maxBytes = if (filter.maxSizeMb > 0L) filter.maxSizeMb * 1024L * 1024L else Long.MAX_VALUE
        val ownFilesPath = context.filesDir.absolutePath

        var added = 0
        var skipped = 0
        var filteredOut = 0
        var seen = 0
        val stack = ArrayDeque<Pair<File, Int>>()
        for (r in roots) stack.addLast(r to 0)
        val visited = HashSet<String>()

        while (stack.isNotEmpty() && seen < 1500) {
            val (dir, depth) = stack.removeLast()
            val canon = try { dir.canonicalPath } catch (_: Throwable) { dir.absolutePath }
            if (!visited.add(canon)) continue
            if (canon.startsWith(ownFilesPath)) continue

            val children = try { dir.listFiles() } catch (_: Throwable) { null } ?: continue
            for (child in children) {
                if (seen >= 1500) break
                val name = child.name
                if (child.isDirectory) {
                    if (!filter.includeSubfolders) continue
                    if (filter.maxDepth > 0 && depth >= filter.maxDepth) continue
                    if (filter.excludeHidden && name.startsWith(".")) continue
                    val lowerDir = name.lowercase()
                    if (excludedKw.any { lowerDir == it || lowerDir.contains(it) }) continue
                    stack.addLast(child to (depth + 1))
                } else if (child.isFile) {
                    val ext = name.substringAfterLast('.', "").lowercase()
                    val fmt = BookFormat.fromExtension(ext) ?: continue
                    if (fmt !in filter.formats) {
                        filteredOut++
                        continue
                    }
                    val size = child.length()
                    if (size < minBytes || size > maxBytes) {
                        filteredOut++
                        continue
                    }
                    seen++
                    onProgress?.invoke(seen, name)
                    val imported = importLocalFile(
                        context = context,
                        srcFile = child,
                        db = db,
                        coverCache = coverCache,
                        lowRam = lowRam,
                        libraryId = libraryId,
                        skipDuplicates = filter.skipDuplicates
                    )
                    if (imported != null) added++ else skipped++
                }
            }
        }
        return FolderImportResult(added, skipped, filteredOut, "Whole Device")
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
                        val size = if (c.isNull(3)) -1L else c.getLong(3)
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
                            if (fmt !in filter.formats || (size >= 0L && (size < minBytes || size > maxBytes))) {
                                filteredOut++
                                continue
                            }
                            val exists = size >= 0L && db.existsBySourceKey("$name|$size")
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

        val items = ArrayList<DiscoveredBook>()
        var filteredOut = 0
        val stack = ArrayDeque<Pair<File, Int>>()
        for (r in roots) stack.addLast(r to 0)
        val visited = HashSet<String>()

        while (stack.isNotEmpty() && items.size < 1500) {
            val (dir, depth) = stack.removeLast()
            val canon = try { dir.canonicalPath } catch (_: Throwable) { dir.absolutePath }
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
                } else if (child.isFile) {
                    val ext = name.substringAfterLast('.', "").lowercase()
                    val fmt = BookFormat.fromExtension(ext) ?: continue
                    val size = child.length()
                    if (fmt !in filter.formats || size < minBytes || size > maxBytes) {
                        filteredOut++
                        continue
                    }
                    val exists = db.existsBySourceKey("$name|$size")
                    if (exists && filter.skipDuplicates) {
                        filteredOut++
                        continue
                    }
                    val relFolder = child.parentFile?.absolutePath
                        ?.replace(primary?.absolutePath ?: "", "")
                        ?.trimStart('/')
                        ?.ifEmpty { "Internal Storage" } ?: "Storage"
                    items.add(DiscoveredBook(name, fmt, size, relFolder, exists, localFile = child))
                }
            }
        }
        items.sortWith(compareBy({ it.alreadyImported }, { it.folderLabel.lowercase() }, { it.name.lowercase() }))
        return ScanResult(items, filteredOut, "Whole Device")
    }

    /** Imports only the subset of DiscoveredBook entries the user checked in the selection dialog. */
    fun importDiscovered(
        context: Context,
        selected: List<DiscoveredBook>,
        db: BookDatabase,
        coverCache: CoverCache,
        lowRam: Boolean,
        libraryId: Long,
        onProgress: ((done: Int, total: Int, name: String) -> Unit)? = null
    ): Int {
        var added = 0
        selected.forEachIndexed { idx, item ->
            onProgress?.invoke(idx + 1, selected.size, item.name)
            val book = when {
                item.localFile != null -> importLocalFile(
                    context, item.localFile, db, coverCache, lowRam, libraryId, skipDuplicates = false
                )
                item.contentUri != null -> importUri(
                    context, item.contentUri, db, coverCache, lowRam, libraryId,
                    knownName = item.name, knownSize = item.sizeBytes, skipDuplicates = false
                )
                else -> null
            }
            if (book != null) added++
        }
        return added
    }

    /** Creates a clean original sample book so users can immediately test both text engines. */
    fun createSampleBook(context: Context, db: BookDatabase, libraryId: Long = 1L): Book {
        val booksDir = File(context.filesDir, "books").apply { mkdirs() }
        val file = File(booksDir, "paperlight_welcome.md")
        val content = """
# Welcome to Paperlight

*A clean-room, ultra-lightweight open-source ebook reader built for speed and 2 GB RAM devices.*

---

## Why This Reader Feels Instant

Many modern Android readers bundle a full **Chromium WebView**, heavy image pipelines, cloud SDKs, analytics, and ad frameworks. On phones with **2 GB of RAM**, spawning those runtimes immediately consumes 120–250 MB of memory and triggers constant garbage-collection pauses.

Paperlight takes a completely different path:

- **Zero WebView by default** — text renders directly onto a native Android `Canvas` using sliced `StaticLayout` objects.
- **Lazy per-chapter loading** — only the active chapter is parsed into memory, even for massive books.
- **Zero ads, zero trackers, zero Google Play Services** — the `INTERNET` permission is not even requested.
- **Dual text engines** — switch live between **Classic Fast**, **Modern Rich**, and optional **Browser WebView** in Settings or the reader typography sheet.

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
- Toggle the **History** tab on or off anytime inside **Settings -> Reading & Controls**.

---

Happy reading. Import any `.epub`, `.txt`, `.md`, `.fb2`, `.pdf`, or `.cbz` file or folder from your bookshelf.
        """.trimIndent()
        file.writeText(content, Charsets.UTF_8)

        val book = Book(
            libraryId = libraryId,
            title = "Welcome to Paperlight",
            author = "Paperlight Guide",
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

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        if (uri.scheme == "content") {
            try {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) return c.getString(0)
                }
            } catch (_: Throwable) {
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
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
        return ext in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
    }

    private fun sha1Short(input: String): String {
        val md = MessageDigest.getInstance("SHA-1").digest(input.toByteArray(Charsets.UTF_8))
        return md.take(8).joinToString("") { "%02x".format(it) }
    }
}
