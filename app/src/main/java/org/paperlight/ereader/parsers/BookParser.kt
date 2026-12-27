package org.paperlight.ereader.parsers

import org.paperlight.ereader.data.BookFontReport
import org.paperlight.ereader.data.BookImageItem
import org.paperlight.ereader.data.SearchHit
import org.paperlight.ereader.data.TocItem
import java.io.Closeable

data class ChapterData(
    val index: Int,
    val title: String,
    val html: String,
    /** Relative resource resolver for EPUB images/assets (returns null if unavailable). */
    val resourceLoader: ((String) -> ByteArray?)? = null,
    /** Resolves a chapter-relative image src to a stable book-wide image key. */
    val imageKeyResolver: ((String) -> String)? = null
)

interface BookParser : Closeable {
    val title: String?
    val author: String?
    val chapterCount: Int
    val toc: List<TocItem>
    val totalApproxChars: Long

    fun open()
    fun readCoverBytes(): ByteArray?
    fun readChapter(index: Int): ChapterData
    fun chapterTitle(index: Int): String
    /** Returns approximate global progress [0..1] for (chapterIndex, charOffset) without loading all chapters. */
    fun estimateProgress(chapterIndex: Int, charOffset: Int, chapterCharLength: Int): Float
    /** Inverse of [estimateProgress]: maps global progress [0..1] to (chapterIndex, fractionWithinChapter [0..1]). */
    fun seekPositionForProgress(fraction: Float): Pair<Int, Float> {
        val f = fraction.coerceIn(0f, 1f)
        if (chapterCount <= 1) return 0 to f
        val scaled = f * chapterCount
        val idx = scaled.toInt().coerceIn(0, chapterCount - 1)
        val inCh = if (f >= 1f) 1f else (scaled - idx).coerceIn(0f, 1f)
        return idx to inCh
    }
    /** Streaming search across chapters without keeping all chapters in RAM simultaneously. */
    fun search(query: String, maxHits: Int = 60): List<SearchHit>
    /** Lists all images bundled inside the book (for Image Gallery viewer). */
    fun listImages(): List<BookImageItem> = emptyList()
    /** Reads raw bytes of one bundled image by its key from listImages(). */
    fun readImage(key: String): ByteArray? = null
    /** Inspects embedded fonts and CSS-referenced fonts (reporting any missing/unsupported fonts). */
    fun inspectFonts(): BookFontReport = BookFontReport()
    /** Reads raw bytes of an embedded font file by its archive path. */
    fun readFontBytes(zipPath: String): ByteArray? = null
    /** Returns optional rich metadata (publisher, language, date, description, etc.). */
    fun readMetadata(): Map<String, String> = emptyMap()
}
