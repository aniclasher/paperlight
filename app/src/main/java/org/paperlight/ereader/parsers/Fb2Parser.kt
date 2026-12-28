package org.paperlight.ereader.parsers

import android.util.Base64
import org.paperlight.ereader.data.SearchHit
import org.paperlight.ereader.data.TocItem
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.FileInputStream

/**
 * Streaming FictionBook 2 (.fb2) parser built on Android's native XmlPullParser.
 */
class Fb2Parser(private val file: File) : BookParser {

    private val chapters = ArrayList<Pair<String, String>>()
    private val tocList = ArrayList<TocItem>()
    private var coverBytes: ByteArray? = null
    private var totalChars = 1L

    override var title: String? = null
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
        val factory = XML_PARSER_FACTORY.get()!!
        val p = factory.newPullParser()
        FileInputStream(file).use { fis ->
            p.setInput(fis, null)
            var event = p.eventType
            var inTitleInfo = false
            var inAuthor = false
            var inBody = false
            var inSection = false
            var inTitleTag = false
            var inBinary = false
            var binaryId: String? = null
            val binaryBuf = StringBuilder()
            var coverId: String? = null
            val firstName = StringBuilder()
            val lastName = StringBuilder()
            val secTitle = StringBuilder()
            val secHtml = StringBuilder()
            val tagStack = ArrayList<String>()

            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val name = p.name.substringAfterLast(':').lowercase()
                        tagStack.add(name)
                        when (name) {
                            "title-info" -> inTitleInfo = true
                            "author" -> if (inTitleInfo) inAuthor = true
                            "image" -> if (inTitleInfo && coverId == null) {
                                for (i in 0 until p.attributeCount) {
                                    if (p.getAttributeName(i).endsWith("href")) {
                                        coverId = p.getAttributeValue(i)?.trimStart('#')
                                    }
                                }
                            }
                            "body" -> inBody = true
                            "section" -> if (inBody) {
                                if (inSection && secHtml.isNotEmpty()) {
                                    val t = secTitle.toString().trim().ifEmpty { "Chapter ${chapters.size + 1}" }
                                    chapters.add(t to secHtml.toString())
                                    tocList.add(TocItem(t, chapters.lastIndex))
                                    secTitle.setLength(0)
                                    secHtml.setLength(0)
                                }
                                inSection = true
                            }
                            "title" -> if (inSection) inTitleTag = true
                            "p" -> if (inSection && !inTitleTag) secHtml.append("<p>")
                            "emphasis" -> if (inSection && !inTitleTag) secHtml.append("<i>")
                            "strong" -> if (inSection && !inTitleTag) secHtml.append("<b>")
                            "empty-line" -> if (inSection) secHtml.append("<br/>")
                            "binary" -> {
                                val id = p.getAttributeValue(null, "id")
                                if (coverId != null && id == coverId) {
                                    inBinary = true
                                    binaryId = id
                                    binaryBuf.setLength(0)
                                }
                            }
                        }
                    }
                    XmlPullParser.TEXT -> {
                        val text = p.text ?: ""
                        val cur = tagStack.lastOrNull() ?: ""
                        when {
                            inBinary && binaryId != null -> {
                                binaryBuf.append(text)
                            }
                            inTitleInfo && cur == "book-title" && title == null -> title = text.trim()
                            inAuthor && cur == "first-name" -> firstName.append(text.trim())
                            inAuthor && cur == "last-name" -> lastName.append(text.trim())
                            inTitleTag && text.isNotBlank() -> secTitle.append(text.trim()).append(' ')
                            inSection && !inTitleTag && text.isNotEmpty() -> secHtml.append(TxtParser.escapeHtml(text))
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val name = p.name.substringAfterLast(':').lowercase()
                        if (tagStack.isNotEmpty()) tagStack.removeAt(tagStack.lastIndex)
                        when (name) {
                            "title-info" -> inTitleInfo = false
                            "author" -> {
                                if (inAuthor && author == null) {
                                    val full = "$firstName $lastName".trim()
                                    if (full.isNotEmpty()) author = full
                                }
                                inAuthor = false
                            }
                            "title" -> if (inTitleTag) {
                                inTitleTag = false
                                val t = secTitle.toString().trim()
                                if (t.isNotEmpty()) secHtml.append("<h2>").append(TxtParser.escapeHtml(t)).append("</h2>")
                            }
                            "p" -> if (inSection && !inTitleTag) secHtml.append("</p>")
                            "emphasis" -> if (inSection && !inTitleTag) secHtml.append("</i>")
                            "strong" -> if (inSection && !inTitleTag) secHtml.append("</b>")
                            "binary" -> {
                                if (inBinary && binaryId != null && binaryBuf.isNotEmpty()) {
                                    try {
                                        coverBytes = Base64.decode(binaryBuf.toString(), Base64.DEFAULT)
                                    } catch (_: Throwable) {
                                    }
                                    binaryBuf.setLength(0)
                                }
                                inBinary = false
                                binaryId = null
                            }
                        }
                    }
                }
                event = p.next()
            }
            if (secHtml.isNotEmpty()) {
                val t = secTitle.toString().trim().ifEmpty { "Chapter ${chapters.size + 1}" }
                chapters.add(t to secHtml.toString())
                tocList.add(TocItem(t, chapters.lastIndex))
            }
        }
        totalChars = chapters.sumOf { it.second.length.toLong() }.coerceAtLeast(1L)
    }

    override fun readCoverBytes(): ByteArray? = coverBytes

    override fun readChapter(index: Int): ChapterData {
        val safe = index.coerceIn(0, chapters.lastIndex.coerceAtLeast(0))
        val (t, html) = chapters.getOrElse(safe) { (title ?: "Book") to "" }
        return ChapterData(safe, t, html)
    }

    override fun chapterTitle(index: Int): String = chapters.getOrNull(index)?.first ?: title ?: "Book"

    override fun estimateProgress(chapterIndex: Int, charOffset: Int, chapterCharLength: Int): Float {
        var before = 0L
        for (i in 0 until chapterIndex.coerceIn(0, chapters.size)) before += chapters[i].second.length
        val len = chapters.getOrNull(chapterIndex)?.second?.length ?: 1
        val frac = if (chapterCharLength > 0) (charOffset.toFloat() / chapterCharLength).coerceIn(0f, 1f) else 0f
        return ((before + len * frac) / totalChars.toDouble()).toFloat().coerceIn(0f, 1f)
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
        val needle = query.trim()
        if (needle.isEmpty()) return emptyList()
        val hits = ArrayList<SearchHit>()
        chapters.forEachIndexed { idx, (t, html) ->
            val plain = HtmlLiteParser.stripToPlainText(html)
            var from = 0
            while (hits.size < maxHits) {
                val f = plain.indexOf(needle, from, ignoreCase = true)
                if (f < 0) break
                val st = (f - 32).coerceAtLeast(0)
                val en = (f + needle.length + 48).coerceAtMost(plain.length)
                hits.add(SearchHit(idx, f, t, plain.substring(st, en).replace('\n', ' ').trim()))
                from = f + needle.length.coerceAtLeast(1)
            }
        }
        return hits
    }

    override fun close() {
        chapters.clear()
        coverBytes = null
    }

    companion object {
        private val XML_PARSER_FACTORY = object : ThreadLocal<XmlPullParserFactory>() {
            override fun initialValue(): XmlPullParserFactory =
                XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }
        }
    }
}
