package org.paperlight.ereader.data

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter

/**
 * Zero-dependency offline JSON backup & restore for Paperlight eReader.
 * Captures libraries, books, reading progress, favorites, bookmarks, highlights,
 * reading history, and all UI/reader preferences into a single portable .json file.
 */
object LocalBackupManager {

    private const val BACKUP_SCHEMA_VERSION = 2

    data class BackupStats(
        val librariesCount: Int,
        val booksCount: Int,
        val bookmarksCount: Int,
        val historyCount: Int,
        val highlightsCount: Int = 0
    )

    data class RestoreStats(
        val librariesRestored: Int,
        val booksAdded: Int,
        val booksUpdated: Int,
        val bookmarksRestored: Int,
        val historyRestored: Int,
        val prefsRestored: Boolean,
        val highlightsRestored: Int = 0
    )

    fun exportToUri(
        context: Context,
        uri: Uri,
        db: BookDatabase,
        prefs: PrefsManager
    ): BackupStats {
        val libraries = db.getLibraries()
        val libNameById = libraries.associate { it.id to it.name }
        val books = db.getAllBooks(SortOrder.ADDED, query = "", libraryId = null, favoritesOnly = false)
        val bookById = books.associateBy { it.id }
        val bookmarks = db.getAllBookmarks()
        val highlights = db.getAllHighlights()
        val history = db.getHistory("")

        val appVersion = runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "unknown"

        val root = JSONObject().apply {
            put("app", "Paperlight")
            put("schemaVersion", BACKUP_SCHEMA_VERSION)
            put("appVersion", appVersion)
            put("exportedAt", System.currentTimeMillis())
            put("preferences", prefs.exportToJson())
        }

        val libsArr = JSONArray()
        for (lib in libraries) {
            libsArr.put(JSONObject().apply {
                put("id", lib.id)
                put("name", lib.name)
                if (!lib.folderUri.isNullOrEmpty()) put("folderUri", lib.folderUri)
                put("createdAt", lib.createdAt)
            })
        }
        root.put("libraries", libsArr)

        val booksArr = JSONArray()
        for (b in books) {
            booksArr.put(JSONObject().apply {
                put("libraryName", libNameById[b.libraryId] ?: "Default")
                put("title", b.title)
                put("author", b.author)
                put("format", b.format.name)
                put("filePath", b.filePath)
                if (!b.coverPath.isNullOrEmpty()) put("coverPath", b.coverPath)
                put("fileSizeBytes", b.fileSizeBytes)
                put("chapterCount", b.chapterCount)
                put("currentChapter", b.currentChapter)
                put("currentCharOffset", b.currentCharOffset)
                put("progress", b.progress.toDouble())
                put("addedAt", b.addedAt)
                put("lastReadAt", b.lastReadAt)
                put("finished", b.finished)
                put("isFavorite", b.isFavorite)
                if (!b.sourceKey.isNullOrEmpty()) put("sourceKey", b.sourceKey)
            })
        }
        root.put("books", booksArr)

        val bmArr = JSONArray()
        for (bm in bookmarks) {
            val b = bookById[bm.bookId] ?: continue
            bmArr.put(JSONObject().apply {
                put("bookFilePath", b.filePath)
                if (!b.sourceKey.isNullOrEmpty()) put("bookSourceKey", b.sourceKey)
                put("bookTitle", b.title)
                put("chapterIndex", bm.chapterIndex)
                put("charOffset", bm.charOffset)
                put("label", bm.label)
                put("createdAt", bm.createdAt)
            })
        }
        root.put("bookmarks", bmArr)

        val hlArr = JSONArray()
        for (hl in highlights) {
            val b = bookById[hl.bookId] ?: continue
            hlArr.put(JSONObject().apply {
                put("bookFilePath", b.filePath)
                if (!b.sourceKey.isNullOrEmpty()) put("bookSourceKey", b.sourceKey)
                put("chapterIndex", hl.chapterIndex)
                put("quoteText", hl.quoteText)
                put("prefixContext", hl.prefixContext)
                put("suffixContext", hl.suffixContext)
                put("startOffset", hl.startOffset)
                put("endOffset", hl.endOffset)
                put("colorKey", HighlightColor.fromKey(hl.colorKey).key)
                if (!hl.note.isNullOrEmpty()) put("note", hl.note)
                put("createdAt", hl.createdAt)
                put("updatedAt", hl.updatedAt)
            })
        }
        root.put("highlights", hlArr)

        val histArr = JSONArray()
        for (h in history) {
            histArr.put(JSONObject().apply {
                put("bookFilePath", h.book.filePath)
                if (!h.book.sourceKey.isNullOrEmpty()) put("bookSourceKey", h.book.sourceKey)
                put("openedAt", h.openedAt)
            })
        }
        root.put("history", histArr)

        val outStream = context.contentResolver.openOutputStream(uri, "wt")
            ?: context.contentResolver.openOutputStream(uri)
            ?: throw IllegalStateException("Unable to open destination file for writing.")
        outStream.use { os ->
            OutputStreamWriter(os, Charsets.UTF_8).use { writer ->
                writer.write(root.toString(2))
                writer.flush()
            }
        }

        return BackupStats(
            librariesCount = libraries.size,
            booksCount = books.size,
            bookmarksCount = bmArr.length(),
            historyCount = histArr.length(),
            highlightsCount = hlArr.length()
        )
    }

    fun restoreFromUri(
        context: Context,
        uri: Uri,
        db: BookDatabase,
        prefs: PrefsManager
    ): RestoreStats {
        val inStream = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Unable to read selected backup file.")
        val rawJson = inStream.use { ins ->
            BufferedReader(InputStreamReader(ins, Charsets.UTF_8)).use { it.readText() }
        }
        val root = JSONObject(rawJson)
        val appTag = root.optString("app", "")
        if (appTag.isNotEmpty() &&
            !appTag.equals("Paperlight", ignoreCase = true) &&
            !appTag.equals("Paperlight eReader", ignoreCase = true)
        ) {
            throw IllegalArgumentException("This JSON file does not appear to be a Paperlight eReader backup.")
        }

        // 1. Restore libraries (merge by case-insensitive name)
        val existingLibs = db.getLibraries().associateBy { it.name.lowercase() }.toMutableMap()
        var libsRestored = 0
        val libsArr = root.optJSONArray("libraries")
        if (libsArr != null) {
            for (i in 0 until libsArr.length()) {
                val obj = libsArr.optJSONObject(i) ?: continue
                val name = obj.optString("name", "").trim()
                if (name.isEmpty()) continue
                val folderUri = obj.optString("folderUri", "").ifBlank { null }
                val key = name.lowercase()
                val existing = existingLibs[key]
                if (existing == null) {
                    val newId = db.createLibrary(name, folderUri)
                    if (newId > 0L) {
                        existingLibs[key] = Library(id = newId, name = name, folderUri = folderUri)
                        libsRestored++
                    }
                } else if (existing.folderUri.isNullOrEmpty() && !folderUri.isNullOrEmpty()) {
                    db.setLibraryFolderUri(existing.id, folderUri)
                }
            }
        }

        // 2. Restore books (match by filePath or sourceKey; update progress/flags or insert)
        var booksAdded = 0
        var booksUpdated = 0
        val bookIdByKey = HashMap<String, Long>()
        val booksArr = root.optJSONArray("books")
        if (booksArr != null) {
            for (i in 0 until booksArr.length()) {
                val obj = booksArr.optJSONObject(i) ?: continue
                val filePath = obj.optString("filePath", "").trim()
                val title = obj.optString("title", "").trim()
                if (filePath.isEmpty() || title.isEmpty()) continue

                val sourceKey = obj.optString("sourceKey", "").ifBlank { null }
                val libName = obj.optString("libraryName", "Default").trim().lowercase()
                val targetLibId = existingLibs[libName]?.id ?: 1L
                val format = BookFormat.fromString(obj.optString("format", "TXT"))
                val author = obj.optString("author", "Unknown Author")
                val coverPath = obj.optString("coverPath", "").ifBlank { null }
                val fileSizeBytes = obj.optLong("fileSizeBytes", 0L)
                val chapterCount = obj.optInt("chapterCount", 1).coerceAtLeast(1)
                val currentChapter = obj.optInt("currentChapter", 0).coerceAtLeast(0)
                val currentCharOffset = obj.optInt("currentCharOffset", 0).coerceAtLeast(0)
                val progress = obj.optDouble("progress", 0.0).toFloat().coerceIn(0f, 1f)
                val addedAt = obj.optLong("addedAt", System.currentTimeMillis())
                val lastReadAt = obj.optLong("lastReadAt", 0L)
                val finished = obj.optBoolean("finished", false)
                val isFavorite = obj.optBoolean("isFavorite", false)

                val existing = db.findBookByPathOrSourceKey(filePath, sourceKey)
                val resolvedId = if (existing != null) {
                    db.updateProgress(existing.id, currentChapter, currentCharOffset, progress, chapterCount)
                    db.setFavorite(existing.id, isFavorite)
                    db.setFinished(existing.id, finished)
                    if (existing.libraryId != targetLibId) {
                        db.moveBookToLibrary(existing.id, targetLibId)
                    }
                    booksUpdated++
                    existing.id
                } else {
                    val inserted = db.insertBook(
                        Book(
                            libraryId = targetLibId,
                            title = title,
                            author = author,
                            format = format,
                            filePath = filePath,
                            coverPath = coverPath,
                            fileSizeBytes = fileSizeBytes,
                            chapterCount = chapterCount,
                            currentChapter = currentChapter,
                            currentCharOffset = currentCharOffset,
                            progress = progress,
                            addedAt = addedAt,
                            lastReadAt = lastReadAt,
                            finished = finished,
                            isFavorite = isFavorite,
                            sourceKey = sourceKey
                        )
                    )
                    if (inserted > 0L) booksAdded++
                    inserted
                }

                if (resolvedId > 0L) {
                    bookIdByKey[filePath] = resolvedId
                    if (!sourceKey.isNullOrEmpty()) bookIdByKey["sk:$sourceKey"] = resolvedId
                }
            }
        }

        // 3. Restore bookmarks (deduplicated per book)
        var bookmarksRestored = 0
        val bmArr = root.optJSONArray("bookmarks")
        if (bmArr != null) {
            val existingByBook = HashMap<Long, MutableSet<String>>()
            for (i in 0 until bmArr.length()) {
                val obj = bmArr.optJSONObject(i) ?: continue
                val fp = obj.optString("bookFilePath", "")
                val sk = obj.optString("bookSourceKey", "").ifBlank { null }
                val bookId = bookIdByKey[fp]
                    ?: sk?.let { bookIdByKey["sk:$it"] }
                    ?: db.findBookByPathOrSourceKey(fp, sk)?.id
                    ?: continue

                val ch = obj.optInt("chapterIndex", 0)
                val off = obj.optInt("charOffset", 0)
                val label = obj.optString("label", "Bookmark")
                val createdAt = obj.optLong("createdAt", System.currentTimeMillis())

                val seen = existingByBook.getOrPut(bookId) {
                    db.getBookmarks(bookId).map { "${it.chapterIndex}:${it.charOffset}:${it.label}" }.toMutableSet()
                }
                val sig = "$ch:$off:$label"
                if (seen.add(sig)) {
                    db.addBookmark(
                        Bookmark(
                            bookId = bookId,
                            chapterIndex = ch,
                            charOffset = off,
                            label = label,
                            createdAt = createdAt
                        )
                    )
                    bookmarksRestored++
                }
            }
        }

        // 3b. Restore highlights (backward-compatible: missing key on v1 backups is skipped)
        var highlightsRestored = 0
        val hlArr = root.optJSONArray("highlights")
        if (hlArr != null) {
            val existingByBook = HashMap<Long, MutableSet<String>>()
            for (i in 0 until hlArr.length()) {
                val obj = hlArr.optJSONObject(i) ?: continue
                val fp = obj.optString("bookFilePath", "")
                val sk = obj.optString("bookSourceKey", "").ifBlank { null }
                val bookId = bookIdByKey[fp]
                    ?: sk?.let { bookIdByKey["sk:$it"] }
                    ?: db.findBookByPathOrSourceKey(fp, sk)?.id
                    ?: continue

                val quoteText = obj.optString("quoteText", "")
                if (quoteText.isBlank()) continue
                val ch = obj.optInt("chapterIndex", 0).coerceAtLeast(0)
                val start = obj.optInt("startOffset", 0).coerceAtLeast(0)
                val end = obj.optInt("endOffset", start).coerceAtLeast(start)
                val prefixContext = obj.optString("prefixContext", "")
                val suffixContext = obj.optString("suffixContext", "")
                val colorKey = HighlightColor.fromKey(obj.optString("colorKey", HighlightColor.YELLOW.key)).key
                val note = if (obj.has("note") && !obj.isNull("note")) {
                    obj.optString("note", "").trim().ifEmpty { null }
                } else {
                    null
                }
                val createdAt = obj.optLong("createdAt", System.currentTimeMillis())
                val updatedAt = obj.optLong("updatedAt", createdAt)

                val seen = existingByBook.getOrPut(bookId) {
                    db.getHighlightsForBook(bookId)
                        .map { "${it.chapterIndex}:${it.startOffset}:${it.endOffset}:${it.quoteText}" }
                        .toMutableSet()
                }
                val sig = "$ch:$start:$end:$quoteText"
                if (seen.add(sig)) {
                    val inserted = db.addHighlight(
                        BookHighlight(
                            bookId = bookId,
                            chapterIndex = ch,
                            quoteText = quoteText,
                            prefixContext = prefixContext,
                            suffixContext = suffixContext,
                            startOffset = start,
                            endOffset = end,
                            colorKey = colorKey,
                            note = note,
                            createdAt = createdAt,
                            updatedAt = updatedAt
                        )
                    )
                    if (inserted > 0L) highlightsRestored++
                }
            }
        }

        // 4. Restore reading history
        var historyRestored = 0
        val histArr = root.optJSONArray("history")
        if (histArr != null) {
            for (i in 0 until histArr.length()) {
                val obj = histArr.optJSONObject(i) ?: continue
                val fp = obj.optString("bookFilePath", "")
                val sk = obj.optString("bookSourceKey", "").ifBlank { null }
                val openedAt = obj.optLong("openedAt", System.currentTimeMillis())
                val bookId = bookIdByKey[fp]
                    ?: sk?.let { bookIdByKey["sk:$it"] }
                    ?: db.findBookByPathOrSourceKey(fp, sk)?.id
                    ?: continue
                db.recordHistory(bookId, openedAt)
                historyRestored++
            }
        }

        // 5. Restore UI & reader preferences
        val prefsObj = root.optJSONObject("preferences")
        val prefsRestored = if (prefsObj != null) {
            prefs.importFromJson(prefsObj)
            true
        } else false

        return RestoreStats(
            librariesRestored = libsRestored,
            booksAdded = booksAdded,
            booksUpdated = booksUpdated,
            bookmarksRestored = bookmarksRestored,
            historyRestored = historyRestored,
            prefsRestored = prefsRestored,
            highlightsRestored = highlightsRestored
        )
    }
}
