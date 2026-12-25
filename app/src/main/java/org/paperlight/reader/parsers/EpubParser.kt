package org.paperlight.reader.parsers

import org.paperlight.reader.data.BookImageItem
import org.paperlight.reader.data.SearchHit
import org.paperlight.reader.data.TocItem
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.StringReader
import java.util.zip.ZipFile

/**
 * Clean-room, ultra-fast lazy EPUB 2 & EPUB 3 parser.
 * Only parses container.xml + OPF + NCX/Nav on open(); chapters are streamed from ZipFile on demand.
 * Memory footprint: kilobytes instead of loading the entire book into RAM.
 */
class EpubParser(private val file: File) : BookParser {

    private var zip: ZipFile? = null
    private var opfDir: String = ""
    private val manifest = HashMap<String, ManifestItem>()
    private val spine = ArrayList<SpineEntry>()
    private val tocList = ArrayList<TocItem>()
    private var coverHref: String? = null
    private var approxChars: Long = 0L

    override var title: String? = null
        private set
    override var author: String? = null
        private set
    override val chapterCount: Int
        get() = spine.size.coerceAtLeast(1)
    override val toc: List<TocItem>
        get() = tocList
    override val totalApproxChars: Long
        get() = approxChars.coerceAtLeast(1L)

    private data class ManifestItem(val id: String, val href: String, val mediaType: String, val properties: String)
    private data class SpineEntry(val href: String, val title: String, val approxBytes: Long, val cumulativeBytes: Long)

    override fun open() {
        val zf = ZipFile(file)
        zip = zf

        val containerXml = readZipText(zf, "META-INF/container.xml") ?: return
        val opfPath = parseContainerOpfPath(containerXml) ?: return
        opfDir = if (opfPath.contains('/')) opfPath.substringBeforeLast('/') + "/" else ""

        val opfXml = readZipText(zf, opfPath) ?: return
        parseOpf(zf, opfXml)

        // Build TOC from EPUB 3 nav or EPUB 2 NCX
        val navItem = manifest.values.firstOrNull { it.properties.contains("nav") }
        if (navItem != null) {
            val navPath = resolvePath(opfDir, navItem.href)
            readZipText(zf, navPath)?.let { parseNavToc(it, navPath) }
        }
        if (tocList.isEmpty()) {
            val ncxItem = manifest.values.firstOrNull {
                it.mediaType.contains("dtbncx") || it.href.endsWith(".ncx", ignoreCase = true)
            }
            if (ncxItem != null) {
                val ncxPath = resolvePath(opfDir, ncxItem.href)
                readZipText(zf, ncxPath)?.let { parseNcxToc(it, ncxPath) }
            }
        }
        if (tocList.isEmpty()) {
            spine.forEachIndexed { idx, s ->
                tocList.add(TocItem(s.title, idx, 0))
            }
        }
    }

    override fun readCoverBytes(): ByteArray? {
        val zf = zip ?: return null
        val href = coverHref ?: manifest.values.firstOrNull {
            it.mediaType.startsWith("image/") && it.href.contains("cover", ignoreCase = true)
        }?.href ?: return null
        val entry = findZipEntry(zf, resolvePath(opfDir, href)) ?: return null
        if (entry.size > 8L * 1024L * 1024L) return null
        return zf.getInputStream(entry).use { it.readBytes() }
    }

    override fun readChapter(index: Int): ChapterData {
        val zf = zip ?: return ChapterData(0, title ?: "Book", "")
        if (spine.isEmpty()) return ChapterData(0, title ?: "Book", "<p>No readable chapters found.</p>")
        val safeIdx = index.coerceIn(0, spine.lastIndex)
        val entry = spine[safeIdx]
        val chapterDir = if (entry.href.contains('/')) entry.href.substringBeforeLast('/') + "/" else ""
        val html = readZipText(zf, entry.href) ?: ""
        val displayTitle = tocList.firstOrNull { it.chapterIndex == safeIdx }?.title ?: entry.title
        return ChapterData(
            index = safeIdx,
            title = displayTitle,
            html = html,
            resourceLoader = { relSrc ->
                val clean = relSrc.substringBefore('#').substringBefore('?')
                val resolved = resolvePath(chapterDir, clean)
                val ze = findZipEntry(zf, resolved) ?: findZipEntry(zf, clean)
                if (ze != null && ze.size <= 6L * 1024L * 1024L) {
                    zf.getInputStream(ze).use { it.readBytes() }
                } else null
            },
            imageKeyResolver = { relSrc ->
                val clean = relSrc.substringBefore('#').substringBefore('?')
                val resolved = resolvePath(chapterDir, clean)
                val ze = findZipEntry(zf, resolved) ?: findZipEntry(zf, clean)
                ze?.name ?: resolved
            }
        )
    }

    override fun listImages(): List<BookImageItem> {
        val zf = zip ?: return emptyList()
        val seen = LinkedHashSet<String>()
        val items = ArrayList<BookImageItem>()
        // Preserve OPF manifest order first so book images appear in reading order
        for (m in manifest.values) {
            if (m.mediaType.startsWith("image/") || isImagePath(m.href)) {
                val resolved = resolvePath(opfDir, m.href)
                val ze = findZipEntry(zf, resolved) ?: continue
                if (seen.add(ze.name)) {
                    items.add(BookImageItem(ze.name, ze.name.substringAfterLast('/'), ze.size))
                }
            }
        }
        // Fallback: include any image entries in the ZIP not declared in manifest
        val e = zf.entries()
        while (e.hasMoreElements()) {
            val ze = e.nextElement()
            if (!ze.isDirectory && isImagePath(ze.name) && seen.add(ze.name)) {
                items.add(BookImageItem(ze.name, ze.name.substringAfterLast('/'), ze.size))
            }
        }
        return items
    }

    override fun readImage(key: String): ByteArray? {
        val zf = zip ?: return null
        val ze = findZipEntry(zf, key) ?: return null
        if (ze.size > 12L * 1024L * 1024L) return null
        return zf.getInputStream(ze).use { it.readBytes() }
    }

    private fun isImagePath(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
    }

    override fun chapterTitle(index: Int): String {
        if (spine.isEmpty()) return title ?: "Book"
        val safeIdx = index.coerceIn(0, spine.lastIndex)
        return tocList.firstOrNull { it.chapterIndex == safeIdx }?.title ?: spine[safeIdx].title
    }

    override fun estimateProgress(chapterIndex: Int, charOffset: Int, chapterCharLength: Int): Float {
        if (spine.isEmpty() || approxChars <= 0L) return 0f
        val safeIdx = chapterIndex.coerceIn(0, spine.lastIndex)
        val sp = spine[safeIdx]
        val fracInChapter = if (chapterCharLength > 0) (charOffset.toFloat() / chapterCharLength).coerceIn(0f, 1f) else 0f
        val done = sp.cumulativeBytes + (sp.approxBytes * fracInChapter)
        return (done / approxChars.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    override fun search(query: String, maxHits: Int): List<SearchHit> {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) return emptyList()
        val hits = ArrayList<SearchHit>()
        val zf = zip ?: return hits
        for (idx in spine.indices) {
            if (hits.size >= maxHits) break
            val raw = readZipText(zf, spine[idx].href) ?: continue
            val plain = HtmlLiteParser.stripToPlainText(raw)
            val lower = plain.lowercase()
            var from = 0
            while (hits.size < maxHits) {
                val found = lower.indexOf(needle, from)
                if (found < 0) break
                val sStart = (found - 36).coerceAtLeast(0)
                val sEnd = (found + needle.length + 52).coerceAtMost(plain.length)
                val snippet = plain.substring(sStart, sEnd).replace('\n', ' ').trim()
                hits.add(SearchHit(idx, found, chapterTitle(idx), snippet))
                from = found + needle.length.coerceAtLeast(1)
            }
        }
        return hits
    }

    override fun close() {
        try {
            zip?.close()
        } catch (_: Throwable) {
        }
        zip = null
    }

    private fun parseContainerOpfPath(xml: String): String? {
        val p = newPullParser(xml)
        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && p.name.substringAfterLast(':') == "rootfile") {
                val fullPath = p.getAttributeValue(null, "full-path")
                if (!fullPath.isNullOrBlank()) return fullPath
            }
            event = p.next()
        }
        return null
    }

    private fun parseOpf(zf: ZipFile, xml: String) {
        val p = newPullParser(xml)
        var event = p.eventType
        var coverId: String? = null
        val spineIds = ArrayList<String>()
        var currentTag = ""

        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val local = p.name.substringAfterLast(':').lowercase()
                    currentTag = local
                    when (local) {
                        "meta" -> {
                            val name = p.getAttributeValue(null, "name")
                            val content = p.getAttributeValue(null, "content")
                            if (name == "cover" && !content.isNullOrBlank()) coverId = content
                        }
                        "item" -> {
                            val id = p.getAttributeValue(null, "id") ?: ""
                            val href = p.getAttributeValue(null, "href") ?: ""
                            val mediaType = p.getAttributeValue(null, "media-type") ?: ""
                            val props = p.getAttributeValue(null, "properties") ?: ""
                            if (id.isNotEmpty() && href.isNotEmpty()) {
                                manifest[id] = ManifestItem(id, href, mediaType, props)
                                if (props.contains("cover-image")) coverHref = href
                            }
                        }
                        "itemref" -> {
                            val idRef = p.getAttributeValue(null, "idref")
                            val linear = p.getAttributeValue(null, "linear")
                            if (!idRef.isNullOrBlank() && linear != "no") spineIds.add(idRef)
                        }
                    }
                }
                XmlPullParser.TEXT -> {
                    val txt = p.text?.trim()
                    if (!txt.isNullOrEmpty()) {
                        when (currentTag) {
                            "title" -> if (title == null) title = txt
                            "creator" -> if (author == null) author = txt
                        }
                    }
                }
                XmlPullParser.END_TAG -> currentTag = ""
            }
            event = p.next()
        }

        if (coverHref == null && coverId != null) {
            coverHref = manifest[coverId]?.href
        }

        var cumulative = 0L
        spineIds.forEachIndexed { i, id ->
            val item = manifest[id] ?: return@forEachIndexed
            val path = resolvePath(opfDir, item.href)
            val ze = findZipEntry(zf, path)
            val sz = (ze?.size ?: 1024L).coerceAtLeast(256L)
            spine.add(SpineEntry(path, "Chapter ${i + 1}", sz, cumulative))
            cumulative += sz
        }
        approxChars = cumulative
    }

    private fun parseNcxToc(xml: String, ncxPath: String) {
        val ncxDir = if (ncxPath.contains('/')) ncxPath.substringBeforeLast('/') + "/" else ""
        val p = newPullParser(xml)
        var event = p.eventType
        var inLabel = false
        var inText = false
        var currentLabel = ""
        var depth = -1
        val hrefToIndex = spine.mapIndexed { i, s -> normalizeKey(s.href) to i }.toMap()

        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (p.name.substringAfterLast(':').lowercase()) {
                        "navpoint" -> depth++
                        "navlabel" -> inLabel = true
                        "text" -> if (inLabel) inText = true
                        "content" -> {
                            val src = p.getAttributeValue(null, "src")?.substringBefore('#')
                            if (!src.isNullOrBlank()) {
                                val resolved = normalizeKey(resolvePath(ncxDir, src))
                                val idx = hrefToIndex[resolved] ?: spine.indexOfFirst {
                                    normalizeKey(it.href).endsWith(resolved.substringAfterLast('/'))
                                }
                                if (idx >= 0 && currentLabel.isNotBlank()) {
                                    tocList.add(TocItem(currentLabel.trim(), idx, depth.coerceAtLeast(0)))
                                }
                                currentLabel = ""
                            }
                        }
                    }
                }
                XmlPullParser.TEXT -> if (inText) currentLabel += p.text ?: ""
                XmlPullParser.END_TAG -> {
                    when (p.name.substringAfterLast(':').lowercase()) {
                        "text" -> inText = false
                        "navlabel" -> inLabel = false
                        "navpoint" -> depth--
                    }
                }
            }
            event = p.next()
        }
    }

    private fun parseNavToc(xml: String, navPath: String) {
        val navDir = if (navPath.contains('/')) navPath.substringBeforeLast('/') + "/" else ""
        val hrefToIndex = spine.mapIndexed { i, s -> normalizeKey(s.href) to i }.toMap()
        val p = newPullParser(xml)
        var event = p.eventType
        var inTocNav = false
        var currentHref: String? = null
        var currentLabel = StringBuilder()
        var depth = 0

        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val local = p.name.substringAfterLast(':').lowercase()
                    if (local == "nav") {
                        val type = p.getAttributeValue(null, "epub:type") ?: p.getAttributeValue(null, "type") ?: ""
                        if (type.contains("toc", ignoreCase = true) || tocList.isEmpty()) inTocNav = true
                    } else if (inTocNav && local == "ol") {
                        depth++
                    } else if (inTocNav && local == "a") {
                        currentHref = p.getAttributeValue(null, "href")?.substringBefore('#')
                        currentLabel.setLength(0)
                    }
                }
                XmlPullParser.TEXT -> if (inTocNav && currentHref != null) {
                    currentLabel.append(p.text ?: "")
                }
                XmlPullParser.END_TAG -> {
                    val local = p.name.substringAfterLast(':').lowercase()
                    if (inTocNav && local == "a" && currentHref != null) {
                        val resolved = normalizeKey(resolvePath(navDir, currentHref!!))
                        val idx = hrefToIndex[resolved] ?: spine.indexOfFirst {
                            normalizeKey(it.href).endsWith(resolved.substringAfterLast('/'))
                        }
                        val label = currentLabel.toString().trim()
                        if (idx >= 0 && label.isNotEmpty()) {
                            tocList.add(TocItem(label, idx, (depth - 1).coerceAtLeast(0)))
                        }
                        currentHref = null
                    } else if (inTocNav && local == "ol") {
                        depth = (depth - 1).coerceAtLeast(0)
                    } else if (local == "nav" && inTocNav && tocList.isNotEmpty()) {
                        return
                    }
                }
            }
            event = p.next()
        }
    }

    private fun newPullParser(xml: String): XmlPullParser {
        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = false
        val parser = factory.newPullParser()
        parser.setInput(StringReader(xml))
        return parser
    }

    private fun readZipText(zf: ZipFile, path: String): String? {
        val entry = findZipEntry(zf, path) ?: return null
        return zf.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private fun findZipEntry(zf: ZipFile, rawPath: String) =
        zf.getEntry(rawPath)
            ?: zf.getEntry(urlDecode(rawPath))
            ?: zf.getEntry(rawPath.trimStart('/'))

    private fun normalizeKey(path: String): String = urlDecode(path).replace('\\', '/').trimStart('/').lowercase()

    private fun urlDecode(s: String): String = try {
        java.net.URLDecoder.decode(s, "UTF-8")
    } catch (_: Throwable) {
        s
    }

    private fun resolvePath(baseDir: String, relative: String): String {
        if (relative.startsWith("/")) return relative.trimStart('/')
        val combined = (baseDir + relative).replace('\\', '/')
        val parts = ArrayList<String>()
        for (seg in combined.split('/')) {
            when (seg) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts.add(seg)
            }
        }
        return parts.joinToString("/")
    }
}
