package org.paperlight.ereader.data

import android.graphics.Color

enum class BookFormat(val label: String) {
    EPUB("EPUB"),
    TXT("TXT"),
    MD("MD"),
    FB2("FB2"),
    PDF("PDF"),
    CBZ("CBZ");

    companion object {
        fun fromExtension(ext: String): BookFormat? = when (ext.lowercase()) {
            "epub" -> EPUB
            "txt", "log" -> TXT
            "md", "markdown" -> MD
            "fb2" -> FB2
            "pdf" -> PDF
            "cbz" -> CBZ
            else -> null
        }

        fun fromString(value: String): BookFormat =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: TXT
    }
}

enum class EngineMode(val title: String, val subtitle: String, val badge: String) {
    RICH(
        title = "Modern Rich",
        subtitle = "Native Canvas engine with headings, tables, blockquotes, lists, drop-caps, captions, clickable images, justification & hyphenation. Zero WebView.",
        badge = "RECOMMENDED"
    ),
    WEBVIEW(
        title = "Browser WebView (Fallback)",
        subtitle = "Offline system Chromium renderer for unusually complex HTML/CSS layouts. Uses higher RAM (100–250 MB).",
        badge = "HIGH RAM"
    );

    companion object {
        fun fromOrdinal(ordinal: Int): EngineMode = when (ordinal) {
            1 -> WEBVIEW
            else -> RICH
        }
    }
}

enum class PageTurnMode(val label: String) {
    INSTANT("Instant"),
    SLIDE("Slide"),
    FADE("Fade");

    companion object {
        fun fromOrdinal(ordinal: Int): PageTurnMode =
            entries.getOrNull(ordinal) ?: INSTANT
    }
}

enum class ReadingTheme(
    val displayName: String,
    val bg: Int,
    val text: Int,
    val muted: Int,
    val surface: Int,
    val accent: Int,
    val divider: Int,
    val isDark: Boolean
) {
    PAPER(
        "Paper",
        Color.parseColor("#FBF8F1"),
        Color.parseColor("#1D1B16"),
        Color.parseColor("#6D675B"),
        Color.parseColor("#FFFFFF"),
        Color.parseColor("#2F5D50"),
        Color.parseColor("#E5DED0"),
        false
    ),
    CREAM(
        "Warm Cream",
        Color.parseColor("#F4ECD8"),
        Color.parseColor("#2C241B"),
        Color.parseColor("#756756"),
        Color.parseColor("#FAF4E6"),
        Color.parseColor("#7B4B2A"),
        Color.parseColor("#E1D5BC"),
        false
    ),
    SEPIA(
        "Sepia",
        Color.parseColor("#E8DEC6"),
        Color.parseColor("#33291E"),
        Color.parseColor("#6E5F4B"),
        Color.parseColor("#F0E7D2"),
        Color.parseColor("#6A4E23"),
        Color.parseColor("#D4C6A8"),
        false
    ),
    SLATE_DARK(
        "Slate Dark",
        Color.parseColor("#1A1D21"),
        Color.parseColor("#D8DCE0"),
        Color.parseColor("#88919C"),
        Color.parseColor("#24282E"),
        Color.parseColor("#6FB8A2"),
        Color.parseColor("#30363E"),
        true
    ),
    AMOLED(
        "AMOLED",
        Color.parseColor("#000000"),
        Color.parseColor("#CFCFCF"),
        Color.parseColor("#7A7A7A"),
        Color.parseColor("#121212"),
        Color.parseColor("#72C4A8"),
        Color.parseColor("#222222"),
        true
    ),
    NORD(
        "Nord",
        Color.parseColor("#2E3440"),
        Color.parseColor("#E5E9F0"),
        Color.parseColor("#9AA4B8"),
        Color.parseColor("#3B4252"),
        Color.parseColor("#88C0D0"),
        Color.parseColor("#434C5E"),
        true
    );

    companion object {
        fun fromOrdinal(ordinal: Int): ReadingTheme =
            entries.getOrNull(ordinal) ?: PAPER
    }
}

enum class SortOrder(val label: String) {
    RECENT("Recently Read"),
    TITLE("Title"),
    AUTHOR("Author"),
    PROGRESS("Progress"),
    ADDED("Date Added");

    companion object {
        fun fromOrdinal(ordinal: Int): SortOrder =
            entries.getOrNull(ordinal) ?: RECENT
    }
}

enum class FontFamilyOption(val label: String) {
    SERIF("Serif"),
    SANS("Sans"),
    MONO("Mono"),
    CUSTOM("Custom"),
    BOOK("Book"),
    CONDENSED("Cond"),
    GARAMOND("Garamond"),
    BASKERVILLE("Baskerville"),
    LORA("Lora"),
    CRIMSON("Crimson");

    companion object {
        fun fromOrdinal(ordinal: Int): FontFamilyOption =
            entries.getOrNull(ordinal) ?: SERIF
    }
}

data class BookFontInfo(
    val familyName: String,
    val zipPath: String,
    val format: String
)

data class BookFontReport(
    val embeddedFonts: List<BookFontInfo> = emptyList(),
    val referencedFamilies: List<String> = emptyList(),
    val missingFamilies: List<String> = emptyList(),
    val unsupportedEmbedded: List<String> = emptyList()
)

data class Library(
    val id: Long = 0L,
    val name: String,
    val folderUri: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

data class Book(
    val id: Long = 0L,
    val libraryId: Long = 1L,
    val title: String,
    val author: String,
    val format: BookFormat,
    val filePath: String,
    val coverPath: String? = null,
    val fileSizeBytes: Long = 0L,
    val chapterCount: Int = 1,
    val currentChapter: Int = 0,
    val currentCharOffset: Int = 0,
    val progress: Float = 0f,
    val addedAt: Long = System.currentTimeMillis(),
    val lastReadAt: Long = 0L,
    val finished: Boolean = false,
    val isFavorite: Boolean = false,
    val sourceKey: String? = null
)

data class HistoryEntry(
    val id: Long,
    val book: Book,
    val openedAt: Long
)

data class ImportFilter(
    val formats: Set<BookFormat> = BookFormat.entries.toSet(),
    val minSizeKb: Long = 0L,
    val maxSizeMb: Long = 0L, // 0 = no limit
    val includeSubfolders: Boolean = true,
    val maxDepth: Int = 0, // 0 = unlimited
    val excludeHidden: Boolean = true,
    val excludedFolderKeywords: String = "android, cache, temp, thumbnails",
    val skipDuplicates: Boolean = true
)

data class BookImageItem(
    val key: String,
    val displayName: String,
    val sizeBytes: Long = 0L
)

data class Bookmark(
    val id: Long = 0L,
    val bookId: Long,
    val chapterIndex: Int,
    val charOffset: Int,
    val label: String,
    val createdAt: Long = System.currentTimeMillis()
)

enum class HighlightColor(
    val key: String,
    val label: String,
    val colorHex: String,
    val darkColorHex: String
) {
    YELLOW("yellow", "Yellow", "#FFE066", "#7A6A1F"),
    GREEN("green", "Green", "#A8E6A3", "#2F6633"),
    BLUE("blue", "Blue", "#A3D2F5", "#29527A"),
    PINK("pink", "Pink", "#F7B7C8", "#7A334B"),
    ORANGE("orange", "Orange", "#FFD09B", "#7A4B1E");

    companion object {
        fun fromKey(key: String?): HighlightColor =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: YELLOW
    }
}

data class BookHighlight(
    val id: Long = 0L,
    val bookId: Long,
    val chapterIndex: Int,
    val quoteText: String,
    val prefixContext: String = "",
    val suffixContext: String = "",
    val startOffset: Int = 0,
    val endOffset: Int = 0,
    val colorKey: String = HighlightColor.YELLOW.key,
    val note: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

data class TocItem(
    val title: String,
    val chapterIndex: Int,
    val level: Int = 0
)

data class SearchHit(
    val chapterIndex: Int,
    val charOffset: Int,
    val chapterTitle: String,
    val snippet: String
)
