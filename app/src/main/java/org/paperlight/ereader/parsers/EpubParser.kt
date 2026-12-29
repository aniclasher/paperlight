package org.paperlight.ereader.parsers

import android.os.ParcelFileDescriptor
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

/**
 * Clean-room, ultra-fast lazy EPUB 2 & EPUB 3 parser.
 * Only parses container.xml + OPF + NCX/Nav on open(); chapters are streamed on demand.
 * Supports:
 * - Standard local Files (native ZipFile fast path)
 * - Duplicate ZIP entries (LenientZipArchive fallback)
 * - Nested wrapper root directories (e.g. wrapper/META-INF/container.xml)
 * - Zero-copy seekable ParcelFileDescriptors (600 MB+ content:// EPUBs with 0 bytes copied)
 */
class EpubParser private constructor(
    private val file: File?,
    private val pfd: ParcelFileDescriptor?
) : BookParser {

    constructor(file: File) : this(file, null)
    constructor(pfd: ParcelFileDescriptor) : this(null, pfd)

    @Volatile
    private var archive: ZipArchive? = null
    private var opfDir: String = ""
    private val manifest = HashMap<String, ManifestItem>()
    private val cssHrefs = ArrayList<String>()
    private var navHref: String? = null
    private var ncxHref: String? = null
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
        val zf = when {
            pfd != null -> ZipArchive.open(pfd)
            file != null -> ZipArchive.open(file)
            else -> return
        }
        archive = zf

        // Locate container.xml at root, or under a nested wrapper folder (common in re-zipped EPUBs)
        var rootPrefix = ""
        var containerXml = readZipText(zf, "META-INF/container.xml")
        var opfPath: String? = null
        if (containerXml == null) {
            var nestedContainer: ZipArchive.ArchiveEntry? = null
            var fallbackOpf: ZipArchive.ArchiveEntry? = null
            for (e in zf.listEntries()) {
                if (e.isDirectory) continue
                val n = e.name
                if (n.endsWith("container.xml", ignoreCase = true) &&
                    n.replace('\\', '/').endsWith("meta-inf/container.xml", ignoreCase = true)
                ) {
                    if (nestedContainer == null || n.length < nestedContainer.name.length) {
                        nestedContainer = e
                    }
                } else if (n.endsWith(".opf", ignoreCase = true)) {
                    if (fallbackOpf == null || n.length < fallbackOpf.name.length) {
                        fallbackOpf = e
                    }
                }
            }
            if (nestedContainer != null) {
                val normName = nestedContainer.name.replace('\\', '/')
                val idx = normName.lowercase().lastIndexOf("meta-inf/container.xml")
                rootPrefix = if (idx > 0) normName.substring(0, idx) else ""
                containerXml = readEntryText(zf, nestedContainer)
            } else {
                // Last-resort fallback: locate the shallowest .opf package anywhere in the archive
                opfPath = fallbackOpf?.name
            }
        }
        if (containerXml != null) {
            val rawOpfPath = parseContainerOpfPath(sanitizeXml(containerXml, "</container>")) ?: return
            opfPath = if (rootPrefix.isNotEmpty()) resolvePath(rootPrefix, rawOpfPath) else rawOpfPath
        }
        val finalOpfPath = opfPath ?: return
        opfDir = if (finalOpfPath.contains('/')) finalOpfPath.substringBeforeLast('/') + "/" else ""

        val opfXml = readZipText(zf, finalOpfPath) ?: return
        parseOpf(zf, sanitizeXml(opfXml, "</package>"))

        // Build TOC from EPUB 3 nav or EPUB 2 NCX (never let a malformed TOC break metadata/cover/opening)
        var spineLookup: SpineLookup? = null
        val navTarget = navHref
        if (navTarget != null) {
            val navPath = resolvePath(opfDir, navTarget)
            readZipText(zf, navPath)?.let { raw ->
                try {
                    val lookup = spineLookup ?: buildSpineLookup().also { spineLookup = it }
                    parseNavToc(sanitizeXml(raw, "</html>"), navPath, lookup)
                } catch (_: Throwable) {
                }
            }
        }
        if (tocList.isEmpty()) {
            val ncxTarget = ncxHref
            if (ncxTarget != null) {
                val ncxPath = resolvePath(opfDir, ncxTarget)
                readZipText(zf, ncxPath)?.let { raw ->
                    try {
                        val lookup = spineLookup ?: buildSpineLookup().also { spineLookup = it }
                        parseNcxToc(sanitizeXml(raw, "</ncx>"), ncxPath, lookup)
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
        val zf = archive ?: return null
        val declaredHref = coverHref
        if (!declaredHref.isNullOrBlank()) {
            val resolved = resolvePath(opfDir, declaredHref)
            readImageEntryWithFallback(zf, resolved)?.let { return it }
        }
        // Fallback: manifest image item mentioning "cover" in href or id
        for (item in manifest.values) {
            if (!(item.mediaType.startsWith("image/") || isImagePath(item.href))) continue
            if (item.href.contains("cover", ignoreCase = true) || item.id.contains("cover", ignoreCase = true)) {
                val resolved = resolvePath(opfDir, item.href)
                readImageEntryWithFallback(zf, resolved)?.let { return it }
            }
        }
        // Last-resort fallback: any image entry in the archive whose filename contains "cover"
        var fallbackEntry: ZipArchive.ArchiveEntry? = null
        for (e in zf.listEntries()) {
            if (e.isDirectory || !isImagePath(e.name)) continue
            val baseName = e.name.replace('\\', '/').substringAfterLast('/')
            if (baseName.contains("cover", ignoreCase = true)) {
                if (fallbackEntry == null || e.name.length < fallbackEntry.name.length) {
                    fallbackEntry = e
                }
            }
        }
        return fallbackEntry?.let { zf.readEntryBytes(it, MAX_DIRECT_READ_BYTES) }
    }

    private fun readImageEntryWithFallback(zf: ZipArchive, resolvedPath: String): ByteArray? {
        zf.readEntryBytesByName(resolvedPath, MAX_DIRECT_READ_BYTES)?.let { return it }
        // Tolerate wrong case or mismatched file extension (e.g. OPF says images/cover.jpg,
        // while archive actually contains images/cover.png with JPEG magic bytes).
        val targetNorm = normalizeKey(resolvedPath)
        val targetStem = targetNorm.substringBeforeLast('.', targetNorm)
        var stemMatch: ZipArchive.ArchiveEntry? = null
        for (e in zf.listEntries()) {
            if (e.isDirectory) continue
            val entryNorm = normalizeKey(e.name)
            if (entryNorm == targetNorm) {
                return zf.readEntryBytes(e, MAX_DIRECT_READ_BYTES)
            }
            if (stemMatch == null && isImagePath(e.name) && entryNorm.substringBeforeLast('.', entryNorm) == targetStem) {
                stemMatch = e
            }
        }
        return stemMatch?.let { zf.readEntryBytes(it, MAX_DIRECT_READ_BYTES) }
    }

    override fun readChapter(index: Int): ChapterData {
        val zf = archive ?: return ChapterData(0, title ?: "Book", "")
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
                val ze = zf.findEntry(resolved) ?: zf.findEntry(clean)
                if (ze != null && ze.size <= 6L * 1024L * 1024L) {
                    zf.readEntryBytes(ze, 6L * 1024L * 1024L)
                } else null
            },
            imageKeyResolver = { relSrc ->
                val clean = relSrc.substringBefore('#').substringBefore('?')
                val resolved = resolvePath(chapterDir, clean)
                val ze = zf.findEntry(resolved) ?: zf.findEntry(clean)
                ze?.name ?: resolved
            }
        )
    }

    override fun listImages(): List<BookImageItem> {
        val zf = archive ?: return emptyList()
        val seen = LinkedHashSet<String>()
        val items = ArrayList<BookImageItem>()
        // Preserve OPF manifest order first so book images appear in reading order
        for (m in manifest.values) {
            if (m.mediaType.startsWith("image/") || isImagePath(m.href)) {
                val resolved = resolvePath(opfDir, m.href)
                val ze = zf.findEntry(resolved) ?: continue
                if (seen.add(ze.name)) {
                    items.add(BookImageItem(ze.name, ze.name.substringAfterLast('/'), ze.size))
                }
            }
        }
        // Fallback: include any image entries in the ZIP not declared in manifest
        for (ze in zf.listEntries()) {
            if (!ze.isDirectory && isImagePath(ze.name) && seen.add(ze.name)) {
                items.add(BookImageItem(ze.name, ze.name.substringAfterLast('/'), ze.size))
            }
        }
        return items
    }

    override fun readImage(key: String): ByteArray? {
        val zf = archive ?: return null
        return zf.readEntryBytesByName(key, 12L * 1024L * 1024L)
    }

    private fun isImagePath(name: String): Boolean = when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg", "png", "webp", "gif", "bmp" -> true
        else -> false
    }

    private fun isFontPath(name: String): Boolean = when (name.substringAfterLast('.', "").lowercase()) {
        "ttf", "otf", "woff", "woff2" -> true
        else -> false
    }

    override fun readMetadata(): Map<String, String> = LinkedHashMap(metadataMap)

    override fun readFontBytes(zipPath: String): ByteArray? {
        val zf = archive ?: return null
        return zf.readEntryBytesByName(zipPath, 8L * 1024L * 1024L)
    }

    override fun inspectFonts(): BookFontReport {
        val zf = archive ?: return BookFontReport()
        val usableFonts = ArrayList<BookFontInfo>()
        val unsupported = LinkedHashSet<String>()
        val seenPaths = HashSet<String>()
        val familyByPath = HashMap<String, String>()

        // 1. Scan CSS files for @font-face declarations and font-family references
        val referenced = LinkedHashSet<String>()

        var totalCssRead = 0
        for (href in cssHrefs) {
            if (totalCssRead >= 256 * 1024) break
            val cssPath = resolvePath(opfDir, href)
            val css = readZipText(zf, cssPath) ?: continue
            totalCssRead += css.length
            if (css.indexOf("font", ignoreCase = true) < 0) continue
            val cssDir = if (cssPath.contains('/')) cssPath.substringBeforeLast('/') + "/" else ""

            // Parse @font-face blocks
            for (match in FONT_FACE_REGEX.findAll(css)) {
                val block = match.groupValues[1]
                val famRaw = FAMILY_DECL_REGEX.find(block)?.groupValues?.get(1)?.trim() ?: ""
                val fam = famRaw.split(',').firstOrNull()?.trim()?.trim('\'', '"') ?: ""
                for (u in URL_REGEX.findAll(block)) {
                    val rawUrl = u.groupValues[1].substringBefore('#').substringBefore('?')
                    val resolved = normalizeKey(resolvePath(cssDir, rawUrl))
                    if (fam.isNotEmpty()) {
                        familyByPath[resolved] = fam
                    }
                }
            }

            // Strip @font-face blocks before collecting referenced font-family names
            val cssWithoutFace = FONT_FACE_REGEX.replace(css, "")
            for (fm in FAMILY_DECL_REGEX.findAll(cssWithoutFace)) {
                val rawList = fm.groupValues[1]
                for (part in rawList.split(',')) {
                    val clean = part.trim().trim('\'', '"').trim()
                    if (clean.isNotEmpty() && !isGenericOrSystemFont(clean)) {
                        referenced.add(clean)
                    }
                }
            }
        }

        // 2. Collect embedded font files in a single pass over ZIP entries
        for (ze in zf.listEntries()) {
            if (ze.isDirectory || !isFontPath(ze.name)) continue
            val entryName = ze.name
            val norm = normalizeKey(entryName)
            if (!seenPaths.add(norm)) continue
            val ext = entryName.substringAfterLast('.', "").lowercase()
            val baseName = entryName.substringAfterLast('/').substringBeforeLast('.')
            val famName = familyByPath[norm] ?: baseName
            if (ext == "ttf" || ext == "otf") {
                usableFonts.add(BookFontInfo(familyName = famName, zipPath = entryName, format = ext))
            } else if (ext == "woff" || ext == "woff2") {
                unsupported.add("$famName (.$ext)")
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
        val needle = query.trim()
        if (needle.isEmpty()) return emptyList()
        val hits = ArrayList<SearchHit>()
        val zf = archive ?: return hits
        for (idx in spine.indices) {
            if (hits.size >= maxHits) break
            val raw = readZipText(zf, spine[idx].href) ?: continue
            val plain = HtmlLiteParser.stripToPlainText(raw)
            var from = 0
            while (hits.size < maxHits) {
                val found = plain.indexOf(needle, from, ignoreCase = true)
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
            archive?.close()
        } catch (_: Throwable) {
        }
        archive = null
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

    private fun parseOpf(zf: ZipArchive, xml: String) {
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
                            var name: String? = null
                            var content: String? = null
                            for (a in 0 until p.attributeCount) {
                                when (p.getAttributeName(a)) {
                                    "name" -> name = p.getAttributeValue(a)
                                    "content" -> content = p.getAttributeValue(a)
                                }
                            }
                            if (name == "cover" && !content.isNullOrBlank()) coverId = content
                        }
                        "item" -> {
                            var id = ""
                            var href = ""
                            var mediaType = ""
                            var props = ""
                            for (a in 0 until p.attributeCount) {
                                when (p.getAttributeName(a)) {
                                    "id" -> id = p.getAttributeValue(a) ?: ""
                                    "href" -> href = p.getAttributeValue(a) ?: ""
                                    "media-type" -> mediaType = p.getAttributeValue(a) ?: ""
                                    "properties" -> props = p.getAttributeValue(a) ?: ""
                                }
                            }
                            if (id.isNotEmpty() && href.isNotEmpty()) {
                                manifest[id] = ManifestItem(id, href, mediaType, props)
                                if (props.contains("cover-image")) coverHref = href
                                if (navHref == null && props.contains("nav")) navHref = href
                                if (ncxHref == null && (mediaType.contains("dtbncx") || href.endsWith(".ncx", ignoreCase = true))) {
                                    ncxHref = href
                                }
                                if (mediaType.contains("css", ignoreCase = true) || href.endsWith(".css", ignoreCase = true)) {
                                    cssHrefs.add(href)
                                }
                            }
                        }
                        "itemref" -> {
                            var idRef: String? = null
                            var linear: String? = null
                            for (a in 0 until p.attributeCount) {
                                when (p.getAttributeName(a)) {
                                    "idref" -> idRef = p.getAttributeValue(a)
                                    "linear" -> linear = p.getAttributeValue(a)
                                }
                            }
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
                                val clean = HtmlLiteParser.stripToPlainText(txt).replace(WS_RUN_REGEX, " ").trim()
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
        spine.ensureCapacity(spineIds.size)
        spineIds.forEachIndexed { i, id ->
            val item = manifest[id] ?: return@forEachIndexed
            val path = resolvePath(opfDir, item.href)
            val ze = zf.findEntry(path)
            val sz = (ze?.size ?: 1024L).coerceAtLeast(256L)
            spine.add(SpineEntry(path, "Chapter ${i + 1}", sz, cumulative))
            cumulative += sz
        }
        approxChars = cumulative
    }

    private class SpineLookup(
        val hrefToIndex: HashMap<String, Int>,
        val fileNameToIndex: HashMap<String, Int>
    ) {
        fun resolve(normalizedPath: String): Int {
            hrefToIndex[normalizedPath]?.let { return it }
            val fileName = normalizedPath.substringAfterLast('/')
            if (fileName.isNotEmpty()) {
                fileNameToIndex[fileName]?.let { return it }
            }
            return -1
        }
    }

    private fun buildSpineLookup(): SpineLookup {
        val cap = (spine.size * 4 / 3) + 1
        val hrefToIndex = HashMap<String, Int>(cap)
        val fileNameToIndex = HashMap<String, Int>(cap)
        for (i in spine.indices) {
            val norm = normalizeKey(spine[i].href)
            hrefToIndex.putIfAbsent(norm, i)
            val fileName = norm.substringAfterLast('/')
            if (fileName.isNotEmpty()) {
                fileNameToIndex.putIfAbsent(fileName, i)
            }
        }
        return SpineLookup(hrefToIndex, fileNameToIndex)
    }

    private fun parseNcxToc(xml: String, ncxPath: String, lookup: SpineLookup) {
        val ncxDir = if (ncxPath.contains('/')) ncxPath.substringBeforeLast('/') + "/" else ""
        val p = newPullParser(xml)
        var event = p.eventType
        var inLabel = false
        var inText = false
        val currentLabel = StringBuilder()
        var depth = -1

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
                                if (currentLabel.isNotBlank()) {
                                    val resolved = normalizeKey(resolvePath(ncxDir, src))
                                    val idx = lookup.resolve(resolved)
                                    if (idx >= 0) {
                                        tocList.add(TocItem(currentLabel.toString().trim(), idx, depth.coerceAtLeast(0)))
                                    }
                                }
                                currentLabel.setLength(0)
                            }
                        }
                    }
                }
                XmlPullParser.TEXT -> if (inText) p.text?.let { currentLabel.append(it) }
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

    private fun parseNavToc(xml: String, navPath: String, lookup: SpineLookup) {
        val navDir = if (navPath.contains('/')) navPath.substringBeforeLast('/') + "/" else ""
        val p = newPullParser(xml)
        var event = p.eventType
        var inTocNav = false
        var currentHref: String? = null
        val currentLabel = StringBuilder()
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
                    p.text?.let { currentLabel.append(it) }
                }
                XmlPullParser.END_TAG -> {
                    val local = p.name.substringAfterLast(':').lowercase()
                    if (inTocNav && local == "a" && currentHref != null) {
                        val resolved = normalizeKey(resolvePath(navDir, currentHref!!))
                        val idx = lookup.resolve(resolved)
                        if (idx >= 0 && currentLabel.isNotBlank()) {
                            tocList.add(TocItem(currentLabel.toString().trim(), idx, (depth - 1).coerceAtLeast(0)))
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
        if (closeIdx >= 0 && closeIdx + closingTag.length < s.length) {
            s = s.substring(0, closeIdx + closingTag.length)
        }
        // Escape bare ampersands without allocating when all entities are already valid XML
        return if (s.indexOf('&') >= 0) escapeBareAmpersands(s) else s
    }

    private fun escapeBareAmpersands(s: String): String {
        val len = s.length
        var amp = s.indexOf('&')
        var sb: StringBuilder? = null
        var copiedUpTo = 0
        while (amp >= 0) {
            if (!isValidXmlEntityAt(s, amp, len)) {
                val out = sb ?: StringBuilder(len + 16).also { sb = it }
                out.append(s, copiedUpTo, amp).append("&amp;")
                copiedUpTo = amp + 1
            }
            amp = s.indexOf('&', amp + 1)
        }
        val out = sb ?: return s
        if (copiedUpTo < len) out.append(s, copiedUpTo, len)
        return out.toString()
    }

    private fun isValidXmlEntityAt(s: String, amp: Int, len: Int): Boolean {
        val semi = s.indexOf(';', amp + 1)
        if (semi <= amp + 1 || semi - amp > 12) return false
        val bodyStart = amp + 1
        val bodyLen = semi - bodyStart
        val first = s[bodyStart]
        if (first == '#') {
            if (bodyLen < 2) return false
            val second = s[bodyStart + 1]
            return if (second == 'x' || second == 'X') {
                if (bodyLen < 3) return false
                for (i in bodyStart + 2 until semi) {
                    val c = s[i]
                    if (c !in '0'..'9' && c !in 'a'..'f' && c !in 'A'..'F') return false
                }
                true
            } else {
                for (i in bodyStart + 1 until semi) {
                    if (s[i] !in '0'..'9') return false
                }
                true
            }
        }
        return when (bodyLen) {
            2 -> s.regionMatches(bodyStart, "lt", 0, 2) || s.regionMatches(bodyStart, "gt", 0, 2)
            3 -> s.regionMatches(bodyStart, "amp", 0, 3)
            4 -> s.regionMatches(bodyStart, "quot", 0, 4) || s.regionMatches(bodyStart, "apos", 0, 4)
            else -> false
        }
    }

    private fun newPullParser(xml: String): XmlPullParser {
        val factory = XML_PARSER_FACTORY.get()!!
        val parser = factory.newPullParser()
        parser.setInput(StringReader(xml))
        return parser
    }

    private fun readZipText(zf: ZipArchive, path: String): String? {
        val bytes = zf.readEntryBytesByName(path, MAX_DIRECT_READ_BYTES) ?: return null
        return bytes.toString(Charsets.UTF_8)
    }

    private fun readEntryText(zf: ZipArchive, entry: ZipArchive.ArchiveEntry): String? {
        val bytes = zf.readEntryBytes(entry, MAX_DIRECT_READ_BYTES) ?: return null
        return bytes.toString(Charsets.UTF_8)
    }

    private fun normalizeKey(path: String): String =
        ZipArchive.urlDecodeIfEncoded(path).replace('\\', '/').trimStart('/').lowercase()

    private fun resolvePath(baseDir: String, relative: String): String {
        if (relative.startsWith("/")) return relative.trimStart('/')
        if (relative.indexOf('\\') < 0 && !relative.contains("..") && !relative.contains("./")) {
            return if (baseDir.isEmpty()) relative else baseDir + relative
        }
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
        private const val MAX_DIRECT_READ_BYTES = 16L * 1024L * 1024L
        private val XML_PARSER_FACTORY = object : ThreadLocal<XmlPullParserFactory>() {
            override fun initialValue(): XmlPullParserFactory =
                XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }
        }
        private val FONT_FACE_REGEX = Regex("""@font-face\s*\{([^}]*)\}""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val FAMILY_DECL_REGEX = Regex("""font-family\s*:\s*([^;}{\n]+)""", RegexOption.IGNORE_CASE)
        private val URL_REGEX = Regex("""url\(\s*['"]?([^)'"\s]+)['"]?\s*\)""", RegexOption.IGNORE_CASE)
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
