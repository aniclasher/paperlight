package org.paperlight.ereader.parsers

import org.paperlight.ereader.data.SearchHit
import org.paperlight.ereader.data.TocItem
import java.io.File

/**
 * Ultra-light Markdown parser with zero external dependencies.
 * Splits sections by top-level `# ` / `## ` headings for instant chapter navigation.
 */
class MarkdownParser(private val file: File) : BookParser {

    private val chapters = ArrayList<Pair<String, String>>()
    private val tocList = ArrayList<TocItem>()
    private var totalChars = 1L

    override var title: String? = file.nameWithoutExtension.replace('_', ' ').trim()
        private set
    override var author: String? = null
        private set
    override val chapterCount: Int
        get() = chapters.size.coerceAtLeast(1)
    override val toc: List<TocItem>
        get() = tocList
    override val totalApproxChars: Long
        get() = totalChars

    override fun open() {
        val raw = file.readText(Charsets.UTF_8).removePrefix("\uFEFF")
        totalChars = raw.length.toLong().coerceAtLeast(1L)
        val lines = raw.replace("\r\n", "\n").split('\n')

        var curTitle = title ?: "Document"
        var curLevel = 0
        val curBuf = StringBuilder()
        var foundFirstHeading = false

        for (line in lines) {
            if (line.startsWith("# ") || line.startsWith("## ")) {
                val h = line.removePrefix("## ").removePrefix("# ").trim()
                if (!foundFirstHeading && line.startsWith("# ")) {
                    title = h
                    foundFirstHeading = true
                }
                if (curBuf.isNotBlank() && chapters.size < 200) {
                    val idx = chapters.size
                    chapters.add(curTitle to curBuf.toString())
                    tocList.add(TocItem(curTitle, idx, curLevel))
                    curBuf.setLength(0)
                }
                curTitle = h
                curLevel = if (line.startsWith("## ")) 1 else 0
            }
            curBuf.append(line).append('\n')
        }
        if (curBuf.isNotBlank() || chapters.isEmpty()) {
            val idx = chapters.size
            chapters.add(curTitle to curBuf.toString())
            tocList.add(TocItem(curTitle, idx, curLevel))
        }
    }

    override fun readCoverBytes(): ByteArray? = null

    override fun readChapter(index: Int): ChapterData {
        val safeIdx = index.coerceIn(0, chapters.lastIndex.coerceAtLeast(0))
        val (chTitle, md) = chapters.getOrElse(safeIdx) { (title ?: "Document") to "" }
        return ChapterData(safeIdx, chTitle, mdToHtml(md))
    }

    override fun chapterTitle(index: Int): String =
        chapters.getOrNull(index)?.first ?: title ?: "Document"

    override fun estimateProgress(chapterIndex: Int, charOffset: Int, chapterCharLength: Int): Float {
        var before = 0L
        for (i in 0 until chapterIndex.coerceIn(0, chapters.size)) before += chapters[i].second.length
        val curLen = chapters.getOrNull(chapterIndex)?.second?.length ?: 1
        val frac = if (chapterCharLength > 0) (charOffset.toFloat() / chapterCharLength).coerceIn(0f, 1f) else 0f
        return ((before + curLen * frac) / totalChars.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    override fun seekPositionForProgress(fraction: Float): Pair<Int, Float> {
        val f = fraction.coerceIn(0f, 1f)
        if (chapters.isEmpty() || totalChars <= 0L) return 0 to 0f
        if (f <= 0f) return 0 to 0f
        if (f >= 1f) return chapters.lastIndex to 1f
        val target = f * totalChars.toDouble()
        var acc = 0L
        for (i in chapters.indices) {
            val len = chapters[i].second.length.toLong()
            if (target < acc + len || i == chapters.lastIndex) {
                val inCh = if (len > 0L) ((target - acc) / len.toDouble()).toFloat().coerceIn(0f, 1f) else 0f
                return i to inCh
            }
            acc += len
        }
        return chapters.lastIndex to 1f
    }

    override fun search(query: String, maxHits: Int): List<SearchHit> {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) return emptyList()
        val hits = ArrayList<SearchHit>()
        chapters.forEachIndexed { idx, (chTitle, text) ->
            val lower = text.lowercase()
            var from = 0
            while (hits.size < maxHits) {
                val found = lower.indexOf(needle, from)
                if (found < 0) break
                val st = (found - 32).coerceAtLeast(0)
                val en = (found + needle.length + 48).coerceAtMost(text.length)
                hits.add(SearchHit(idx, found, chTitle, text.substring(st, en).replace('\n', ' ').trim()))
                from = found + needle.length.coerceAtLeast(1)
            }
        }
        return hits
    }

    override fun close() {
        chapters.clear()
    }

    private fun mdToHtml(md: String): String {
        val sb = StringBuilder(md.length + 256)
        val lines = md.split('\n')
        var inCode = false
        var inList = false
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.startsWith("```")) {
                if (inList) { sb.append("</ul>"); inList = false }
                inCode = !inCode
                sb.append(if (inCode) "<pre>" else "</pre>")
                continue
            }
            if (inCode) {
                sb.append(TxtParser.escapeHtml(line)).append('\n')
                continue
            }
            if (trimmed.isEmpty()) {
                if (inList) { sb.append("</ul>"); inList = false }
                continue
            }
            when {
                trimmed == "---" || trimmed == "***" -> {
                    if (inList) { sb.append("</ul>"); inList = false }
                    sb.append("<hr/>")
                }
                trimmed.startsWith("### ") -> {
                    if (inList) { sb.append("</ul>"); inList = false }
                    sb.append("<h3>").append(inlineMd(trimmed.drop(4))).append("</h3>")
                }
                trimmed.startsWith("## ") -> {
                    if (inList) { sb.append("</ul>"); inList = false }
                    sb.append("<h2>").append(inlineMd(trimmed.drop(3))).append("</h2>")
                }
                trimmed.startsWith("# ") -> {
                    if (inList) { sb.append("</ul>"); inList = false }
                    sb.append("<h1>").append(inlineMd(trimmed.drop(2))).append("</h1>")
                }
                trimmed.startsWith("> ") -> {
                    if (inList) { sb.append("</ul>"); inList = false }
                    sb.append("<blockquote>").append(inlineMd(trimmed.drop(2))).append("</blockquote>")
                }
                trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
                    if (!inList) { sb.append("<ul>"); inList = true }
                    sb.append("<li>").append(inlineMd(trimmed.drop(2))).append("</li>")
                }
                ORDERED_LIST_REGEX.matches(trimmed) -> {
                    if (!inList) { sb.append("<ul>"); inList = true }
                    sb.append("<li>").append(inlineMd(trimmed.substringAfter('.').trim())).append("</li>")
                }
                else -> {
                    if (inList) { sb.append("</ul>"); inList = false }
                    sb.append("<p>").append(inlineMd(trimmed)).append("</p>")
                }
            }
        }
        if (inList) sb.append("</ul>")
        if (inCode) sb.append("</pre>")
        return sb.toString()
    }

    private fun inlineMd(raw: String): String {
        var s = TxtParser.escapeHtml(raw)
        s = INLINE_CODE_REGEX.replace(s, "<code>$1</code>")
        s = BOLD_STAR_REGEX.replace(s, "<b>$1</b>")
        s = ITALIC_STAR_REGEX.replace(s, "<i>$1</i>")
        return s
    }

    companion object {
        private val ORDERED_LIST_REGEX = Regex("^\\d+\\.\\s+.*")
        private val INLINE_CODE_REGEX = Regex("`([^`]+)`")
        private val BOLD_STAR_REGEX = Regex("\\*\\*([^*]+)\\*\\*")
        private val ITALIC_STAR_REGEX = Regex("\\*([^*]+)\\*")
    }
}
