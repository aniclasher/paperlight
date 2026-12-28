package org.paperlight.ereader.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class BookDatabase(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE libraries (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                folder_uri TEXT,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            INSERT INTO libraries (id, name, folder_uri, created_at)
            VALUES (1, 'Main Library', NULL, ${System.currentTimeMillis()})
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE books (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                library_id INTEGER NOT NULL DEFAULT 1,
                title TEXT NOT NULL,
                author TEXT NOT NULL,
                format TEXT NOT NULL,
                file_path TEXT NOT NULL UNIQUE,
                cover_path TEXT,
                file_size INTEGER NOT NULL DEFAULT 0,
                chapter_count INTEGER NOT NULL DEFAULT 1,
                current_chapter INTEGER NOT NULL DEFAULT 0,
                current_char_offset INTEGER NOT NULL DEFAULT 0,
                progress REAL NOT NULL DEFAULT 0,
                added_at INTEGER NOT NULL,
                last_read_at INTEGER NOT NULL DEFAULT 0,
                finished INTEGER NOT NULL DEFAULT 0,
                is_favorite INTEGER NOT NULL DEFAULT 0,
                source_key TEXT,
                FOREIGN KEY(library_id) REFERENCES libraries(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE bookmarks (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                book_id INTEGER NOT NULL,
                chapter_index INTEGER NOT NULL,
                char_offset INTEGER NOT NULL,
                label TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                FOREIGN KEY(book_id) REFERENCES books(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE history (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                book_id INTEGER NOT NULL,
                opened_at INTEGER NOT NULL,
                FOREIGN KEY(book_id) REFERENCES books(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE highlights (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                book_id INTEGER NOT NULL,
                chapter_index INTEGER NOT NULL,
                quote_text TEXT NOT NULL,
                prefix_context TEXT NOT NULL DEFAULT '',
                suffix_context TEXT NOT NULL DEFAULT '',
                start_offset INTEGER NOT NULL DEFAULT 0,
                end_offset INTEGER NOT NULL DEFAULT 0,
                color_key TEXT NOT NULL DEFAULT 'yellow',
                note TEXT,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                FOREIGN KEY(book_id) REFERENCES books(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_books_lib ON books(library_id)")
        db.execSQL("CREATE INDEX idx_books_fav ON books(is_favorite)")
        db.execSQL("CREATE INDEX idx_books_source_key ON books(source_key)")
        db.execSQL("CREATE INDEX idx_bookmarks_book ON bookmarks(book_id)")
        db.execSQL("CREATE INDEX idx_history_time ON history(opened_at DESC)")
        db.execSQL("CREATE INDEX idx_highlights_book_chapter ON highlights(book_id, chapter_index)")
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
        try { db.enableWriteAheadLogging() } catch (_: Throwable) {}
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS libraries (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    name TEXT NOT NULL,
                    folder_uri TEXT,
                    created_at INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                INSERT OR IGNORE INTO libraries (id, name, folder_uri, created_at)
                VALUES (1, 'Main Library', NULL, ${System.currentTimeMillis()})
                """.trimIndent()
            )
            try { db.execSQL("ALTER TABLE books ADD COLUMN library_id INTEGER NOT NULL DEFAULT 1") } catch (_: Throwable) {}
            try { db.execSQL("ALTER TABLE books ADD COLUMN is_favorite INTEGER NOT NULL DEFAULT 0") } catch (_: Throwable) {}
            try { db.execSQL("ALTER TABLE books ADD COLUMN source_key TEXT") } catch (_: Throwable) {}
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS history (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    book_id INTEGER NOT NULL,
                    opened_at INTEGER NOT NULL,
                    FOREIGN KEY(book_id) REFERENCES books(id) ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_books_lib ON books(library_id)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_books_fav ON books(is_favorite)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_history_time ON history(opened_at DESC)")
        }
        if (oldVersion < 3) {
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_books_source_key ON books(source_key)")
        }
        if (oldVersion < 4) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS highlights (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    book_id INTEGER NOT NULL,
                    chapter_index INTEGER NOT NULL,
                    quote_text TEXT NOT NULL,
                    prefix_context TEXT NOT NULL DEFAULT '',
                    suffix_context TEXT NOT NULL DEFAULT '',
                    start_offset INTEGER NOT NULL DEFAULT 0,
                    end_offset INTEGER NOT NULL DEFAULT 0,
                    color_key TEXT NOT NULL DEFAULT 'yellow',
                    note TEXT,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL,
                    FOREIGN KEY(book_id) REFERENCES books(id) ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_highlights_book_chapter ON highlights(book_id, chapter_index)")
        }
    }

    // --- Libraries ---

    @Synchronized
    fun getLibraries(): List<Library> {
        val list = ArrayList<Library>()
        readableDatabase.query("libraries", null, null, null, null, null, "id ASC").use { c ->
            while (c.moveToNext()) {
                list.add(
                    Library(
                        id = c.getLong(c.getColumnIndexOrThrow("id")),
                        name = c.getString(c.getColumnIndexOrThrow("name")),
                        folderUri = c.getString(c.getColumnIndexOrThrow("folder_uri")),
                        createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"))
                    )
                )
            }
        }
        if (list.isEmpty()) {
            val id = createLibrary("Main Library", null)
            list.add(Library(id = id, name = "Main Library"))
        }
        return list
    }

    @Synchronized
    fun getLibrary(id: Long): Library? {
        readableDatabase.query("libraries", null, "id=?", arrayOf(id.toString()), null, null, null).use { c ->
            return if (c.moveToFirst()) {
                Library(
                    id = c.getLong(c.getColumnIndexOrThrow("id")),
                    name = c.getString(c.getColumnIndexOrThrow("name")),
                    folderUri = c.getString(c.getColumnIndexOrThrow("folder_uri")),
                    createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"))
                )
            } else null
        }
    }

    @Synchronized
    fun createLibrary(name: String, folderUri: String? = null): Long {
        val cv = ContentValues().apply {
            put("name", name.trim().ifEmpty { "New Library" })
            put("folder_uri", folderUri)
            put("created_at", System.currentTimeMillis())
        }
        return writableDatabase.insert("libraries", null, cv)
    }

    @Synchronized
    fun renameLibrary(id: Long, newName: String) {
        val cv = ContentValues().apply { put("name", newName.trim().ifEmpty { "Library" }) }
        writableDatabase.update("libraries", cv, "id=?", arrayOf(id.toString()))
    }

    @Synchronized
    fun setLibraryFolderUri(id: Long, folderUri: String?) {
        val cv = ContentValues().apply { put("folder_uri", folderUri) }
        writableDatabase.update("libraries", cv, "id=?", arrayOf(id.toString()))
    }

    @Synchronized
    fun deleteLibrary(id: Long, moveBooksToId: Long = 1L) {
        if (id == 1L) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            val cv = ContentValues().apply { put("library_id", moveBooksToId) }
            db.update("books", cv, "library_id=?", arrayOf(id.toString()))
            db.delete("libraries", "id=?", arrayOf(id.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun countBooksInLibrary(libraryId: Long): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM books WHERE library_id=?", arrayOf(libraryId.toString())).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    @Synchronized
    fun getLibraryBookCounts(): Map<Long, Int> {
        val map = HashMap<Long, Int>()
        readableDatabase.rawQuery("SELECT library_id, COUNT(*) FROM books GROUP BY library_id", null).use { c ->
            while (c.moveToNext()) map[c.getLong(0)] = c.getInt(1)
        }
        return map
    }

    // --- Books ---

    @Synchronized
    fun insertBook(book: Book): Long {
        val cv = ContentValues().apply {
            put("library_id", book.libraryId)
            put("title", book.title)
            put("author", book.author)
            put("format", book.format.name)
            put("file_path", book.filePath)
            put("cover_path", book.coverPath)
            put("file_size", book.fileSizeBytes)
            put("chapter_count", book.chapterCount)
            put("current_chapter", book.currentChapter)
            put("current_char_offset", book.currentCharOffset)
            put("progress", book.progress)
            put("added_at", book.addedAt)
            put("last_read_at", book.lastReadAt)
            put("finished", if (book.finished) 1 else 0)
            put("is_favorite", if (book.isFavorite) 1 else 0)
            put("source_key", book.sourceKey)
        }
        return writableDatabase.insertWithOnConflict("books", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun insertBooksBatch(books: List<Book>): List<Book> {
        if (books.isEmpty()) return emptyList()
        val result = ArrayList<Book>(books.size)
        val db = writableDatabase
        db.beginTransaction()
        try {
            val cv = ContentValues(16)
            for (book in books) {
                cv.clear()
                cv.put("library_id", book.libraryId)
                cv.put("title", book.title)
                cv.put("author", book.author)
                cv.put("format", book.format.name)
                cv.put("file_path", book.filePath)
                cv.put("cover_path", book.coverPath)
                cv.put("file_size", book.fileSizeBytes)
                cv.put("chapter_count", book.chapterCount)
                cv.put("current_chapter", book.currentChapter)
                cv.put("current_char_offset", book.currentCharOffset)
                cv.put("progress", book.progress)
                cv.put("added_at", book.addedAt)
                cv.put("last_read_at", book.lastReadAt)
                cv.put("finished", if (book.finished) 1 else 0)
                cv.put("is_favorite", if (book.isFavorite) 1 else 0)
                cv.put("source_key", book.sourceKey)
                val id = db.insertWithOnConflict("books", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                if (id > 0L) result.add(book.copy(id = id))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return result
    }

    @Synchronized
    fun getAllSourceKeys(): HashSet<String> {
        val set = HashSet<String>()
        readableDatabase.rawQuery("SELECT source_key FROM books WHERE source_key IS NOT NULL", null).use { c ->
            while (c.moveToNext()) {
                c.getString(0)?.let { if (it.isNotEmpty()) set.add(it) }
            }
        }
        return set
    }

    @Synchronized
    fun existsBySourceKey(sourceKey: String): Boolean {
        readableDatabase.rawQuery("SELECT 1 FROM books WHERE source_key=? LIMIT 1", arrayOf(sourceKey)).use { c ->
            return c.moveToFirst()
        }
    }

    @Synchronized
    fun findBookByPathOrSourceKey(filePath: String, sourceKey: String?): Book? {
        readableDatabase.query("books", null, "file_path=?", arrayOf(filePath), null, null, null, "1").use { c ->
            if (c.moveToFirst()) return c.toBook()
        }
        if (!sourceKey.isNullOrBlank()) {
            readableDatabase.query("books", null, "source_key=?", arrayOf(sourceKey), null, null, null, "1").use { c ->
                if (c.moveToFirst()) return c.toBook()
            }
        }
        return null
    }

    @Synchronized
    fun getAllBooks(sort: SortOrder, query: String = "", libraryId: Long? = null, favoritesOnly: Boolean = false): List<Book> {
        val orderBy = when (sort) {
            SortOrder.RECENT -> "CASE WHEN last_read_at > 0 THEN 0 ELSE 1 END, last_read_at DESC, added_at DESC"
            SortOrder.TITLE -> "title COLLATE NOCASE ASC"
            SortOrder.AUTHOR -> "author COLLATE NOCASE ASC, title COLLATE NOCASE ASC"
            SortOrder.PROGRESS -> "progress DESC, last_read_at DESC"
            SortOrder.ADDED -> "added_at DESC"
        }
        val clauses = ArrayList<String>()
        val args = ArrayList<String>()
        if (libraryId != null) {
            clauses.add("library_id = ?")
            args.add(libraryId.toString())
        }
        if (favoritesOnly) {
            clauses.add("is_favorite = 1")
        }
        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            clauses.add("(title LIKE ? OR author LIKE ?)")
            args.add("%$trimmed%")
            args.add("%$trimmed%")
        }
        val selection = if (clauses.isEmpty()) null else clauses.joinToString(" AND ")
        val argArr = if (args.isEmpty()) null else args.toTypedArray()
        val list = ArrayList<Book>()
        readableDatabase.query("books", null, selection, argArr, null, null, orderBy).use { c ->
            while (c.moveToNext()) list.add(c.toBook())
        }
        return list
    }

    @Synchronized
    fun getBook(id: Long): Book? {
        readableDatabase.query("books", null, "id=?", arrayOf(id.toString()), null, null, null).use { c ->
            return if (c.moveToFirst()) c.toBook() else null
        }
    }

    @Synchronized
    fun getMostRecentBook(libraryId: Long? = null): Book? {
        val sel = if (libraryId != null) "last_read_at > 0 AND library_id=?" else "last_read_at > 0"
        val args = if (libraryId != null) arrayOf(libraryId.toString()) else null
        readableDatabase.query("books", null, sel, args, null, null, "last_read_at DESC", "1").use { c ->
            return if (c.moveToFirst()) c.toBook() else null
        }
    }

    @Synchronized
    fun updateProgress(bookId: Long, chapter: Int, charOffset: Int, progress: Float, chapterCount: Int) {
        val cv = ContentValues().apply {
            put("current_chapter", chapter)
            put("current_char_offset", charOffset)
            put("progress", progress.coerceIn(0f, 1f))
            put("chapter_count", chapterCount.coerceAtLeast(1))
            put("last_read_at", System.currentTimeMillis())
            if (progress >= 0.995f) put("finished", 1)
        }
        writableDatabase.update("books", cv, "id=?", arrayOf(bookId.toString()))
    }

    @Synchronized
    fun updateMetadata(bookId: Long, title: String, author: String) {
        val cv = ContentValues().apply {
            put("title", title.trim().ifEmpty { "Untitled" })
            put("author", author.trim().ifEmpty { "Unknown Author" })
        }
        writableDatabase.update("books", cv, "id=?", arrayOf(bookId.toString()))
    }

    @Synchronized
    fun updateRepairedMetadata(
        bookId: Long,
        title: String,
        author: String,
        coverPath: String?,
        chapterCount: Int
    ) {
        val cv = ContentValues().apply {
            put("title", title.trim().ifEmpty { "Untitled" })
            put("author", author.trim().ifEmpty { "Unknown Author" })
            if (!coverPath.isNullOrBlank()) put("cover_path", coverPath)
            put("chapter_count", chapterCount.coerceAtLeast(1))
        }
        writableDatabase.update("books", cv, "id=?", arrayOf(bookId.toString()))
    }

    @Synchronized
    fun moveBookToLibrary(bookId: Long, targetLibraryId: Long) {
        val cv = ContentValues().apply { put("library_id", targetLibraryId) }
        writableDatabase.update("books", cv, "id=?", arrayOf(bookId.toString()))
    }

    @Synchronized
    fun setFavorite(bookId: Long, favorite: Boolean) {
        val cv = ContentValues().apply { put("is_favorite", if (favorite) 1 else 0) }
        writableDatabase.update("books", cv, "id=?", arrayOf(bookId.toString()))
    }

    @Synchronized
    fun setFinished(bookId: Long, finished: Boolean) {
        val cv = ContentValues().apply {
            put("finished", if (finished) 1 else 0)
            if (finished) put("progress", 1f)
        }
        writableDatabase.update("books", cv, "id=?", arrayOf(bookId.toString()))
    }

    @Synchronized
    fun deleteBook(bookId: Long) {
        val db = writableDatabase
        val idArg = arrayOf(bookId.toString())
        db.beginTransaction()
        try {
            db.delete("highlights", "book_id=?", idArg)
            db.delete("bookmarks", "book_id=?", idArg)
            db.delete("history", "book_id=?", idArg)
            db.delete("books", "id=?", idArg)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // --- History ---

    @Synchronized
    fun recordHistory(bookId: Long, openedAt: Long = System.currentTimeMillis()) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            // Keep a clean timeline: avoid duplicate consecutive entries for the same book
            db.delete("history", "book_id=?", arrayOf(bookId.toString()))
            val cv = ContentValues().apply {
                put("book_id", bookId)
                put("opened_at", openedAt)
            }
            db.insert("history", null, cv)
            // Cap history to latest 200 items to stay ultra-light
            db.execSQL("DELETE FROM history WHERE id NOT IN (SELECT id FROM history ORDER BY opened_at DESC LIMIT 200)")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun getHistory(query: String = ""): List<HistoryEntry> {
        val trimmed = query.trim()
        val sql = if (trimmed.isEmpty()) {
            """
            SELECT h.id AS h_id, h.opened_at AS h_opened, b.*
            FROM history h
            INNER JOIN books b ON b.id = h.book_id
            ORDER BY h.opened_at DESC
            LIMIT 200
            """.trimIndent()
        } else {
            """
            SELECT h.id AS h_id, h.opened_at AS h_opened, b.*
            FROM history h
            INNER JOIN books b ON b.id = h.book_id
            WHERE b.title LIKE ? OR b.author LIKE ?
            ORDER BY h.opened_at DESC
            LIMIT 200
            """.trimIndent()
        }
        val args = if (trimmed.isEmpty()) null else arrayOf("%$trimmed%", "%$trimmed%")
        val list = ArrayList<HistoryEntry>()
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                val hId = c.getLong(c.getColumnIndexOrThrow("h_id"))
                val openedAt = c.getLong(c.getColumnIndexOrThrow("h_opened"))
                list.add(HistoryEntry(hId, c.toBook(), openedAt))
            }
        }
        return list
    }

    @Synchronized
    fun deleteHistoryEntry(historyId: Long) {
        writableDatabase.delete("history", "id=?", arrayOf(historyId.toString()))
    }

    @Synchronized
    fun clearHistory() {
        writableDatabase.delete("history", null, null)
    }

    // --- Bookmarks ---

    @Synchronized
    fun addBookmark(bookmark: Bookmark): Long {
        val cv = ContentValues().apply {
            put("book_id", bookmark.bookId)
            put("chapter_index", bookmark.chapterIndex)
            put("char_offset", bookmark.charOffset)
            put("label", bookmark.label)
            put("created_at", bookmark.createdAt)
        }
        return writableDatabase.insert("bookmarks", null, cv)
    }

    @Synchronized
    fun getBookmarks(bookId: Long): List<Bookmark> {
        val list = ArrayList<Bookmark>()
        readableDatabase.query(
            "bookmarks", null, "book_id=?", arrayOf(bookId.toString()), null, null, "chapter_index ASC, char_offset ASC"
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    Bookmark(
                        id = c.getLong(c.getColumnIndexOrThrow("id")),
                        bookId = c.getLong(c.getColumnIndexOrThrow("book_id")),
                        chapterIndex = c.getInt(c.getColumnIndexOrThrow("chapter_index")),
                        charOffset = c.getInt(c.getColumnIndexOrThrow("char_offset")),
                        label = c.getString(c.getColumnIndexOrThrow("label")),
                        createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"))
                    )
                )
            }
        }
        return list
    }

    @Synchronized
    fun getAllBookmarks(): List<Bookmark> {
        val list = ArrayList<Bookmark>()
        readableDatabase.query("bookmarks", null, null, null, null, null, "book_id ASC, chapter_index ASC, char_offset ASC").use { c ->
            while (c.moveToNext()) {
                list.add(
                    Bookmark(
                        id = c.getLong(c.getColumnIndexOrThrow("id")),
                        bookId = c.getLong(c.getColumnIndexOrThrow("book_id")),
                        chapterIndex = c.getInt(c.getColumnIndexOrThrow("chapter_index")),
                        charOffset = c.getInt(c.getColumnIndexOrThrow("char_offset")),
                        label = c.getString(c.getColumnIndexOrThrow("label")),
                        createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"))
                    )
                )
            }
        }
        return list
    }

    @Synchronized
    fun deleteBookmark(id: Long) {
        writableDatabase.delete("bookmarks", "id=?", arrayOf(id.toString()))
    }

    // --- Highlights ---

    @Synchronized
    fun addHighlight(highlight: BookHighlight): Long {
        val now = System.currentTimeMillis()
        val createdAt = if (highlight.createdAt > 0L) highlight.createdAt else now
        val updatedAt = if (highlight.updatedAt > 0L) highlight.updatedAt else createdAt
        val start = highlight.startOffset.coerceAtLeast(0)
        val end = highlight.endOffset.coerceAtLeast(start)
        val cv = ContentValues(11).apply {
            put("book_id", highlight.bookId)
            put("chapter_index", highlight.chapterIndex.coerceAtLeast(0))
            put("quote_text", highlight.quoteText)
            put("prefix_context", highlight.prefixContext)
            put("suffix_context", highlight.suffixContext)
            put("start_offset", start)
            put("end_offset", end)
            put("color_key", HighlightColor.fromKey(highlight.colorKey).key)
            put("note", highlight.note?.trim()?.ifEmpty { null })
            put("created_at", createdAt)
            put("updated_at", updatedAt)
        }
        return writableDatabase.insert("highlights", null, cv)
    }

    @Synchronized
    fun getHighlight(id: Long): BookHighlight? {
        readableDatabase.query(
            "highlights", null, "id=?", arrayOf(id.toString()), null, null, null, "1"
        ).use { c ->
            return c.readHighlights().firstOrNull()
        }
    }

    @Synchronized
    fun getHighlightsForBook(bookId: Long): List<BookHighlight> {
        readableDatabase.query(
            "highlights",
            null,
            "book_id=?",
            arrayOf(bookId.toString()),
            null,
            null,
            "chapter_index ASC, start_offset ASC, created_at ASC"
        ).use { c ->
            return c.readHighlights()
        }
    }

    @Synchronized
    fun getHighlightsForChapter(bookId: Long, chapterIndex: Int): List<BookHighlight> {
        readableDatabase.query(
            "highlights",
            null,
            "book_id=? AND chapter_index=?",
            arrayOf(bookId.toString(), chapterIndex.toString()),
            null,
            null,
            "start_offset ASC, created_at ASC"
        ).use { c ->
            return c.readHighlights()
        }
    }

    @Synchronized
    fun getAllHighlights(): List<BookHighlight> {
        readableDatabase.query(
            "highlights",
            null,
            null,
            null,
            null,
            null,
            "book_id ASC, chapter_index ASC, start_offset ASC, created_at ASC"
        ).use { c ->
            return c.readHighlights()
        }
    }

    @Synchronized
    fun updateHighlight(highlight: BookHighlight): Boolean {
        if (highlight.id <= 0L) return false
        val start = highlight.startOffset.coerceAtLeast(0)
        val end = highlight.endOffset.coerceAtLeast(start)
        val cv = ContentValues(8).apply {
            put("quote_text", highlight.quoteText)
            put("prefix_context", highlight.prefixContext)
            put("suffix_context", highlight.suffixContext)
            put("start_offset", start)
            put("end_offset", end)
            put("color_key", HighlightColor.fromKey(highlight.colorKey).key)
            put("note", highlight.note?.trim()?.ifEmpty { null })
            put("updated_at", System.currentTimeMillis())
        }
        return writableDatabase.update("highlights", cv, "id=?", arrayOf(highlight.id.toString())) > 0
    }

    @Synchronized
    fun deleteHighlight(id: Long): Boolean {
        return writableDatabase.delete("highlights", "id=?", arrayOf(id.toString())) > 0
    }

    @Synchronized
    fun deleteHighlightsForBook(bookId: Long): Int {
        return writableDatabase.delete("highlights", "book_id=?", arrayOf(bookId.toString()))
    }

    private fun Cursor.readHighlights(): List<BookHighlight> {
        if (!moveToFirst()) return emptyList()
        val idIdx = getColumnIndexOrThrow("id")
        val bookIdIdx = getColumnIndexOrThrow("book_id")
        val chapterIdx = getColumnIndexOrThrow("chapter_index")
        val quoteIdx = getColumnIndexOrThrow("quote_text")
        val prefixIdx = getColumnIndexOrThrow("prefix_context")
        val suffixIdx = getColumnIndexOrThrow("suffix_context")
        val startIdx = getColumnIndexOrThrow("start_offset")
        val endIdx = getColumnIndexOrThrow("end_offset")
        val colorIdx = getColumnIndexOrThrow("color_key")
        val noteIdx = getColumnIndexOrThrow("note")
        val createdIdx = getColumnIndexOrThrow("created_at")
        val updatedIdx = getColumnIndexOrThrow("updated_at")
        val list = ArrayList<BookHighlight>(count.coerceAtLeast(1))
        do {
            list.add(
                BookHighlight(
                    id = getLong(idIdx),
                    bookId = getLong(bookIdIdx),
                    chapterIndex = getInt(chapterIdx),
                    quoteText = getString(quoteIdx),
                    prefixContext = getString(prefixIdx) ?: "",
                    suffixContext = getString(suffixIdx) ?: "",
                    startOffset = getInt(startIdx),
                    endOffset = getInt(endIdx),
                    colorKey = HighlightColor.fromKey(getString(colorIdx)).key,
                    note = if (isNull(noteIdx)) null else getString(noteIdx),
                    createdAt = getLong(createdIdx),
                    updatedAt = getLong(updatedIdx)
                )
            )
        } while (moveToNext())
        return list
    }

    private fun Cursor.toBook(): Book = Book(
        id = getLong(getColumnIndexOrThrow("id")),
        libraryId = getLong(getColumnIndexOrThrow("library_id")),
        title = getString(getColumnIndexOrThrow("title")),
        author = getString(getColumnIndexOrThrow("author")),
        format = BookFormat.fromString(getString(getColumnIndexOrThrow("format"))),
        filePath = getString(getColumnIndexOrThrow("file_path")),
        coverPath = getString(getColumnIndexOrThrow("cover_path")),
        fileSizeBytes = getLong(getColumnIndexOrThrow("file_size")),
        chapterCount = getInt(getColumnIndexOrThrow("chapter_count")),
        currentChapter = getInt(getColumnIndexOrThrow("current_chapter")),
        currentCharOffset = getInt(getColumnIndexOrThrow("current_char_offset")),
        progress = getFloat(getColumnIndexOrThrow("progress")),
        addedAt = getLong(getColumnIndexOrThrow("added_at")),
        lastReadAt = getLong(getColumnIndexOrThrow("last_read_at")),
        finished = getInt(getColumnIndexOrThrow("finished")) != 0,
        isFavorite = getInt(getColumnIndexOrThrow("is_favorite")) != 0,
        sourceKey = getString(getColumnIndexOrThrow("source_key"))
    )

    companion object {
        private const val DB_NAME = "paperlight.db"
        private const val DB_VERSION = 4
    }
}
