package org.paperlight.ereader.parsers

import org.paperlight.ereader.data.BookFontInfo
import org.paperlight.ereader.data.BookFontReport
import org.paperlight.ereader.data.BookImageItem
import org.paperlight.ereader.data.BundledFonts
import org.paperlight.ereader.data.SearchHit
import org.paperlight.ereader.data.TocItem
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
    private var hasEmbeddedToc = false
    private val tocTitleByChapter = HashMap<Int, String>()
    private var sortedTocByChapter: List<TocItem> = emptyList()
    private val cachedHeadingByChapter = java.util.concurrent.ConcurrentHashMap<Int, String>()
    private var coverHref: String? = null
    private var approxChars: Long = 0L
    private val metadataMap = LinkedHashMap<String, String>()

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
        val opfPath = parseContainerOpfPath(sanitizeXml(containerXml, "</container>")) ?: return
        opfDir = if (opfPath.contains('/')) opfPath.substringBeforeLast('/') + "/" else ""

        val opfXml = readZipText(zf, opfPath) ?: return
        parseOpf(zf, sanitizeXml(opfXml, "</package>"))

        // Build TOC from EPUB 3 nav or EPUB 2 NCX (never let a malformed TOC break metadata/cover/opening)
        val navItem = manifest.values.firstOrNull { it.properties.contains("nav") }
        if (navItem != null) {
            val navPath = resolvePath(opfDir, navItem.href)
            readZipText(zf, navPath)?.let { raw ->
                try {
                    parseNavToc(sanitizeXml(raw, "</html>"), navPath)
                } catch (_: Throwable) {
                }
            }
        }
        if (tocList.isEmpty()) {
            val ncxItem = manifest.values.firstOrNull {
                it.mediaType.contains("dtbncx") || it.href.endsWith(".ncx", ignoreCase = true)
            }
            if (ncxItem != null) {
                val ncxPath = resolvePath(opfDir, ncxItem.href)
                readZipText(zf, ncxPath)?.let { raw ->
                    try {
                        parseNcxToc(sanitizeXml(raw, "</ncx>"), ncxPath)
                    } catch (_: Throwable) {
                    }
                }
            }
        }
        if (tocList.isNotEmpty()) {
            hasEmbeddedToc = true
            for (item in tocList) {
                if (item.title.isNotBlank()) {
                    tocTitleByChapter.putIfAbsent(item.chapterIndex, item.title.trim())
                }
            }
            sortedTocByChapter = tocList
                .filter { it.title.isNotBlank() }
                .sortedBy { it.chapterIndex }
        } else {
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
        // Cache inline <h1> heading only for spine files without an exact TOC title (e.g. broken NCX entries)
        if (!tocTitleByChapter.containsKey(safeIdx) && !cachedHeadingByChapter.containsKey(safeIdx)) {
            extractChapterHeading(html)?.let { cachedHeadingByChapter[safeIdx] = it }
        }
        val displayTitle = chapterTitle(safeIdx)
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

    private fun isFontPath(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in setOf("ttf", "otf", "woff", "woff2")
    }

    override fun readMetadata(): Map<String, String> = LinkedHashMap(metadataMap)

    override fun readFontBytes(zipPath: String): ByteArray? {
        val zf = zip ?: return null
        val ze = findZipEntry(zf, zipPath) ?: return null
        if (ze.size > 8L * 1024L * 1024L) return null
        return zf.getInputStream(ze).use { it.readBytes() }
    }

    override fun inspectFonts(): BookFontReport {
        val zf = zip ?: return BookFontReport()
        val usableFonts = ArrayList<BookFontInfo>()
        val unsupported = LinkedHashSet<String>()
        val seenPaths = HashSet<String>()
        val familyByPath = HashMap<String, String>()

        // 1. Scan CSS files for @font-face declarations and font-family references
        val referenced = LinkedHashSet<String>()
        val fontFaceRegex = Regex("""@font-face\s*\{([^}]*)\}""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val familyDeclRegex = Regex("""font-family\s*:\s*([^;}{\n]+)""", RegexOption.IGNORE_CASE)
        val urlRegex = Regex("""url\(\s*['"]?([^)'"\s]+)['"]?\s*\)""", RegexOption.IGNORE_CASE)

        var totalCssRead = 0
        for (m in manifest.values) {
            if (totalCssRead >= 256 * 1024) break
            val isCss = m.mediaType.contains("css", ignoreCase = true) || m.href.endsWith(".css", ignoreCase = true)
            if (!isCss) continue
            val cssPath = resolvePath(opfDir, m.href)
            val cssDir = if (cssPath.contains('/')) cssPath.substringBeforeLast('/') + "/" else ""
            val css = readZipText(zf, cssPath) ?: continue
            totalCssRead += css.length

            // Parse @font-face blocks
            for (match in fontFaceRegex.findAll(css)) {
                val block = match.groupValues[1]
                val famRaw = familyDeclRegex.find(block)?.groupValues?.get(1)?.trim() ?: ""
                val fam = famRaw.split(',').firstOrNull()?.trim()?.trim('\'', '"') ?: ""
                for (u in urlRegex.findAll(block)) {
                    val rawUrl = u.groupValues[1].substringBefore('#').substringBefore('?')
                    val resolved = normalizeKey(resolvePath(cssDir, rawUrl))
                    if (fam.isNotEmpty()) {
                        familyByPath[resolved] = fam
                    }
                }
            }

            // Strip @font-face blocks before collecting referenced font-family names
            val cssWithoutFace = fontFaceRegex.replace(css, "")
            for (fm in familyDeclRegex.findAll(cssWithoutFace)) {
                val rawList = fm.groupValues[1]
                for (part in rawList.split(',')) {
                    val clean = part.trim().trim('\'', '"').trim()
                    if (clean.isNotEmpty() && !isGenericOrSystemFont(clean)) {
                        referenced.add(clean)
                    }
                }
            }
        }

        // 2. Collect embedded font files from manifest and ZIP entries
        fun registerFontEntry(entryName: String) {
            val norm = normalizeKey(entryName)
            if (!seenPaths.add(norm)) return
            val ext = entryName.substringAfterLast('.', "").lowercase()
            val baseName = entryName.substringAfterLast('/').substringBeforeLast('.')
            val famName = familyByPath[norm] ?: baseName
            if (ext == "ttf" || ext == "otf") {
                usableFonts.add(BookFontInfo(familyName = famName, zipPath = entryName, format = ext))
            } else if (ext == "woff" || ext == "woff2") {
                unsupported.add("$famName (.$ext)")
            }
        }

        for (m in manifest.values) {
            if (isFontPath(m.href) || m.mediaType.contains("font", ignoreCase = true)) {
                val resolved = resolvePath(opfDir, m.href)
                val ze = findZipEntry(zf, resolved) ?: continue
                registerFontEntry(ze.name)
            }
        }
        val entries = zf.entries()
        while (entries.hasMoreElements()) {
            val ze = entries.nextElement()
            if (!ze.isDirectory && isFontPath(ze.name)) {
                registerFontEntry(ze.name)
            }
        }

        // 3. Determine which referenced font families are missing from usable embedded fonts
        val availableKeys = HashSet<String>()
        for (f in usableFonts) {
            availableKeys.add(normalizeFontName(f.familyName))
            val stem = f.zipPath.substringAfterLast('/').substringBeforeLast('.')
            availableKeys.add(normalizeFontName(stem))
        }
        val missing = ArrayList<String>()
        for (ref in referenced) {
            if (BundledFonts.isCoveredByBundledFont(ref)) continue
            val normRef = normalizeFontName(ref)
            val matched = availableKeys.any { avail ->
                avail == normRef || avail.contains(normRef) || normRef.contains(avail)
            }
            if (!matched) {
                missing.add(ref)
            }
        }

        return BookFontReport(
            embeddedFonts = usableFonts,
            referencedFamilies = referenced.toList(),
            missingFamilies = missing,
            unsupportedEmbedded = unsupported.toList()
        )
    }

    private fun normalizeFontName(name: String): String =
        FONT_NORMALIZE_REGEX.replace(name.lowercase(), "")

    private fun isGenericOrSystemFont(name: String): Boolean {
        val low = name.lowercase().trim()
        if (low in SYSTEM_AND_FALLBACK_FONTS) return true
        // Common CJK/Korean/Japanese publisher fallback font families (Android supplies CJK system fallbacks)
        return low.startsWith("kopub") || low.startsWith("nanum") || low.startsWith("malgun") ||
            low.startsWith("hiragino") || low.startsWith("yu gothic") || low.startsWith("yu mincho") ||
            low.startsWith("yugothic") || low.startsWith("yumincho") || low.startsWith("ms gothic") ||
            low.startsWith("ms mincho") || low.startsWith("msgothic") || low.startsWith("msmincho") ||
            low.startsWith("noto serif") || low.startsWith("noto sans") || low.startsWith("liberation ") ||
            low.startsWith("dejavu ") || low.startsWith("source sans")
    }

    override fun chapterTitle(index: Int): String {
        if (spine.isEmpty()) return title ?: "Book"
        val safeIdx = index.coerceIn(0, spine.lastIndex)
        tocTitleByChapter[safeIdx]?.let { return it }
        cachedHeadingByChapter[safeIdx]?.let { return it }
        if (!hasEmbeddedToc) return ""
        // Binary search for the active TOC section at or before safeIdx so multi-part chapters
        // (e.g. chapter1_1.xhtml after an illustration insert) keep their real chapter title
        // instead of falling back to the synthetic chronological spine number ("Chapter 8").
        val sorted = sortedTocByChapter
        var lo = 0
        var hi = sorted.lastIndex
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (sorted[mid].chapterIndex <= safeIdx) {
                found = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return if (found >= 0) sorted[found].title else ""
    }

    private fun extractChapterHeading(html: String): String? {
        val m = H1_HEADING_REGEX.find(html) ?: return null
        val cleaned = HtmlLiteParser.stripToPlainText(m.groupValues[1])
            .replace(WS_RUN_REGEX, " ")
            .trim()
        if (cleaned.isEmpty() || cleaned.length > 120) return null
        val bookTitle = title?.trim()
        if (!bookTitle.isNullOrEmpty() && cleaned.equals(bookTitle, ignoreCase = true)) return null
        return cleaned
    }

    override fun estimateProgress(chapterIndex: Int, charOffset: Int, chapterCharLength: Int): Float {
        if (spine.isEmpty() || approxChars <= 0L) return 0f
        val safeIdx = chapterIndex.coerceIn(0, spine.lastIndex)
        val sp = spine[safeIdx]
        val fracInChapter = if (chapterCharLength > 0) (charOffset.toFloat() / chapterCharLength).coerceIn(0f, 1f) else 0f
        val done = sp.cumulativeBytes + (sp.approxBytes * fracInChapter)
        return (done / approxChars.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    override fun seekPositionForProgress(fraction: Float): Pair<Int, Float> {
        val f = fraction.coerceIn(0f, 1f)
        if (spine.isEmpty() || approxChars <= 0L) return 0 to 0f
        if (f <= 0f) return 0 to 0f
        if (f >= 1f) return spine.lastIndex to 1f
        val targetByte = f * approxChars.toDouble()
        var lo = 0
        var hi = spine.lastIndex
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (spine[mid].cumulativeBytes <= targetByte) lo = mid else hi = mid - 1
        }
        val sp = spine[lo]
        val inCh = if (sp.approxBytes > 0L) {
            ((targetByte - sp.cumulativeBytes) / sp.approxBytes.toDouble()).toFloat().coerceIn(0f, 1f)
        } else 0f
        return lo to inCh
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
                            "publisher" -> metadataMap.putIfAbsent("Publisher", txt)
                            "language" -> metadataMap.putIfAbsent("Language", txt.uppercase())
                            "date" -> metadataMap.putIfAbsent("Published", txt.take(10))
                            "identifier" -> if (txt.length <= 48) metadataMap.putIfAbsent("Identifier", txt)
                            "subject" -> {
                                val existing = metadataMap["Subjects"]
                                if (existing == null) metadataMap["Subjects"] = txt
                                else if (existing.length < 90 && !existing.contains(txt, ignoreCase = true)) {
                                    metadataMap["Subjects"] = "$existing, $txt"
                                }
                            }
                            "description" -> {
                                val clean = HtmlLiteParser.stripToPlainText(txt).replace("""\s+""".toRegex(), " ").trim()
                                if (clean.isNotEmpty()) metadataMap.putIfAbsent("Description", clean.take(360))
                            }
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

    private fun sanitizeXml(raw: String, closingTag: String): String {
        var s = raw
        // Strip UTF-8 BOM and any leading noise (e.g. stray markdown fences like ```xml)
        val firstLt = s.indexOf('<')
        if (firstLt > 0) s = s.substring(firstLt)
        // Strip trailing noise after the root closing tag (e.g. stray ``` from machine translation)
        val closeIdx = s.lastIndexOf(closingTag, ignoreCase = true)
        if (closeIdx >= 0) {
            s = s.substring(0, closeIdx + closingTag.length)
        }
        // Escape bare ampersands that aren't already XML/numeric entities
        if (s.indexOf('&') >= 0) {
            s = BARE_AMP_REGEX.replace(s, "&amp;")
        }
        return s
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

    companion object {
        private val BARE_AMP_REGEX = Regex("&(?!(?:amp|lt|gt|quot|apos|#\\d+|#x[0-9a-fA-F]+);)")
        private val FONT_NORMALIZE_REGEX = Regex("[^\\p{L}\\p{N}]")
        private val H1_HEADING_REGEX = Regex("<h1\\b[^>]*>([\\s\\S]*?)</h1>", RegexOption.IGNORE_CASE)
        private val WS_RUN_REGEX = Regex("\\s+")
        private val SYSTEM_AND_FALLBACK_FONTS = setOf(
            "serif", "sans-serif", "sansserif", "monospace", "monospaced", "cursive", "fantasy",
            "system-ui", "ui-serif", "ui-sans-serif", "ui-monospace",
            "inherit", "initial", "unset", "default", "normal",
            "-apple-system", "blinkmacsystemfont", "segoe ui",
            "roboto", "droid sans", "droid serif", "droid sans mono",
            "noto serif", "noto sans", "noto sans cjk", "noto serif cjk",
            "sans-serif-condensed", "sans-serif-light", "sans-serif-medium", "sans-serif-thin",
            "arial", "arial unicode ms", "helvetica", "helvetica neue",
            "times", "times new roman", "timesnewroman", "timesnewromanps",
            "georgia", "palatino", "palatino linotype", "book antiqua",
            "verdana", "tahoma", "trebuchet ms", "calibri", "cambria", "candara", "corbel", "constantia",
            "lucida sans", "lucida sans unicode", "lucida grande", "lucida console",
            "courier", "courier new", "couriernew", "courier prime",
            "consolas", "monaco", "menlo", "ubuntu mono", "inconsolata", "source code pro", "jetbrains mono",
            "ubuntu", "amazon ember", "open sans", "inter", "lato", "tinos", "arimo", "cousine",
            "ng", "meiryo", "batang", "dotum", "gulim", "gungsuh", "simsun", "simhei", "microsoft yahei",
            "pingfang sc", "pingfang tc", "apple sd gothic neo"
        )
    }
}
