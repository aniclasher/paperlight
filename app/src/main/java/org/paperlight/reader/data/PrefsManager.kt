package org.paperlight.reader.data

import android.app.ActivityManager
import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

class PrefsManager(context: Context) {

    private val sp: SharedPreferences =
        context.getSharedPreferences("paperlight_prefs", Context.MODE_PRIVATE)

    val deviceTotalRamMb: Long = run {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        mi.totalMem / (1024L * 1024L)
    }

    val isSystemLowRamDevice: Boolean = run {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        am.isLowRamDevice || deviceTotalRamMb in 1..2800
    }

    init {
        if (!sp.contains(KEY_INIT_DONE)) {
            sp.edit()
                .putBoolean(KEY_INIT_DONE, true)
                .putBoolean(KEY_LOW_RAM_MODE, isSystemLowRamDevice)
                .putInt(KEY_ENGINE_MODE, EngineMode.RICH.ordinal)
                .putInt(KEY_PAGE_TURN_MODE, if (isSystemLowRamDevice) PageTurnMode.INSTANT.ordinal else PageTurnMode.SLIDE.ordinal)
                .apply()
        }
        // Migrate removed CLASSIC engine (v1.x ordinal 0) safely to RICH
        if (!sp.contains(KEY_ENGINE_MIGRATED_V2)) {
            val oldOrd = sp.getInt(KEY_ENGINE_MODE, 1)
            val newOrd = if (oldOrd == 2) EngineMode.WEBVIEW.ordinal else EngineMode.RICH.ordinal
            sp.edit()
                .putInt(KEY_ENGINE_MODE, newOrd)
                .putBoolean(KEY_ENGINE_MIGRATED_V2, true)
                .apply()
        }
    }

    var engineMode: EngineMode
        get() = EngineMode.fromOrdinal(sp.getInt(KEY_ENGINE_MODE, EngineMode.RICH.ordinal))
        set(v) = sp.edit().putInt(KEY_ENGINE_MODE, v.ordinal).apply()

    var lowRamMode: Boolean
        get() = sp.getBoolean(KEY_LOW_RAM_MODE, isSystemLowRamDevice)
        set(v) = sp.edit().putBoolean(KEY_LOW_RAM_MODE, v).apply()

    var theme: ReadingTheme
        get() = ReadingTheme.fromOrdinal(sp.getInt(KEY_THEME, ReadingTheme.PAPER.ordinal))
        set(v) = sp.edit().putInt(KEY_THEME, v.ordinal).apply()

    var fontFamily: FontFamilyOption
        get() = FontFamilyOption.fromOrdinal(sp.getInt(KEY_FONT_FAMILY, FontFamilyOption.SERIF.ordinal))
        set(v) = sp.edit().putInt(KEY_FONT_FAMILY, v.ordinal).apply()

    var customFontPath: String?
        get() = sp.getString(KEY_CUSTOM_FONT_PATH, null)
        set(v) = sp.edit().putString(KEY_CUSTOM_FONT_PATH, v).apply()

    var fontSizeSp: Float
        get() = sp.getFloat(KEY_FONT_SIZE_SP, 18.5f).coerceIn(12f, 36f)
        set(v) = sp.edit().putFloat(KEY_FONT_SIZE_SP, v.coerceIn(12f, 36f)).apply()

    var lineSpacingMult: Float
        get() = sp.getFloat(KEY_LINE_SPACING, 1.48f).coerceIn(1.1f, 2.2f)
        set(v) = sp.edit().putFloat(KEY_LINE_SPACING, v.coerceIn(1.1f, 2.2f)).apply()

    var marginHorizontalDp: Int
        get() = sp.getInt(KEY_MARGIN_H, 22).coerceIn(8, 48)
        set(v) = sp.edit().putInt(KEY_MARGIN_H, v.coerceIn(8, 48)).apply()

    var marginVerticalDp: Int
        get() = sp.getInt(KEY_MARGIN_V, 20).coerceIn(8, 48)
        set(v) = sp.edit().putInt(KEY_MARGIN_V, v.coerceIn(8, 48)).apply()

    var paragraphSpacingDp: Int
        get() = sp.getInt(KEY_PARA_SPACING, 10).coerceIn(0, 28)
        set(v) = sp.edit().putInt(KEY_PARA_SPACING, v.coerceIn(0, 28)).apply()

    var firstLineIndent: Boolean
        get() = sp.getBoolean(KEY_FIRST_INDENT, true)
        set(v) = sp.edit().putBoolean(KEY_FIRST_INDENT, v).apply()

    var justifyText: Boolean
        get() = sp.getBoolean(KEY_JUSTIFY, false)
        set(v) = sp.edit().putBoolean(KEY_JUSTIFY, v).apply()

    var boldText: Boolean
        get() = sp.getBoolean(KEY_BOLD_TEXT, false)
        set(v) = sp.edit().putBoolean(KEY_BOLD_TEXT, v).apply()

    var continuousScroll: Boolean
        get() = sp.getBoolean(KEY_CONTINUOUS_SCROLL, false)
        set(v) = sp.edit().putBoolean(KEY_CONTINUOUS_SCROLL, v).apply()

    var pageTurnMode: PageTurnMode
        get() = PageTurnMode.fromOrdinal(sp.getInt(KEY_PAGE_TURN_MODE, PageTurnMode.SLIDE.ordinal))
        set(v) = sp.edit().putInt(KEY_PAGE_TURN_MODE, v.ordinal).apply()

    var volumeKeysTurnPages: Boolean
        get() = sp.getBoolean(KEY_VOLUME_KEYS, true)
        set(v) = sp.edit().putBoolean(KEY_VOLUME_KEYS, v).apply()

    var keepScreenOn: Boolean
        get() = sp.getBoolean(KEY_KEEP_SCREEN_ON, true)
        set(v) = sp.edit().putBoolean(KEY_KEEP_SCREEN_ON, v).apply()

    var immersiveFullscreen: Boolean
        get() = sp.getBoolean(KEY_IMMERSIVE_FULLSCREEN, false)
        set(v) = sp.edit().putBoolean(KEY_IMMERSIVE_FULLSCREEN, v).apply()

    var showStatusStrip: Boolean
        get() = sp.getBoolean(KEY_SHOW_STATUS_STRIP, true)
        set(v) = sp.edit().putBoolean(KEY_SHOW_STATUS_STRIP, v).apply()

    var showProgressBar: Boolean
        get() = sp.getBoolean(KEY_SHOW_PROGRESS_BAR, true)
        set(v) = sp.edit().putBoolean(KEY_SHOW_PROGRESS_BAR, v).apply()

    var showTimeRemaining: Boolean
        get() = sp.getBoolean(KEY_SHOW_TIME_REMAINING, true)
        set(v) = sp.edit().putBoolean(KEY_SHOW_TIME_REMAINING, v).apply()

    var showClock: Boolean
        get() = sp.getBoolean(KEY_SHOW_CLOCK, true)
        set(v) = sp.edit().putBoolean(KEY_SHOW_CLOCK, v).apply()

    var showBattery: Boolean
        get() = sp.getBoolean(KEY_SHOW_BATTERY, true)
        set(v) = sp.edit().putBoolean(KEY_SHOW_BATTERY, v).apply()

    var autoScrollSpeedPxPerSec: Int
        get() = sp.getInt(KEY_AUTO_SCROLL_SPEED, 48).coerceIn(15, 220)
        set(v) = sp.edit().putInt(KEY_AUTO_SCROLL_SPEED, v.coerceIn(15, 220)).apply()

    var ttsSpeed: Float
        get() = sp.getFloat(KEY_TTS_SPEED, 1.0f).coerceIn(0.6f, 2.2f)
        set(v) = sp.edit().putFloat(KEY_TTS_SPEED, v.coerceIn(0.6f, 2.2f)).apply()

    var cbzRtlMode: Boolean
        get() = sp.getBoolean(KEY_CBZ_RTL_MODE, false)
        set(v) = sp.edit().putBoolean(KEY_CBZ_RTL_MODE, v).apply()

    // --- UI & Layout Customizations ---

    /** 0 = Auto (3 on phones, 4-5 on tablets), or explicit 2, 3, 4 columns. */
    var gridColumns: Int
        get() = sp.getInt(KEY_GRID_COLUMNS, 0).coerceIn(0, 4)
        set(v) = sp.edit().putInt(KEY_GRID_COLUMNS, v.coerceIn(0, 4)).apply()

    /** 0 = Compact, 1 = Standard, 2 = Spacious. */
    var cardDensity: Int
        get() = sp.getInt(KEY_CARD_DENSITY, 1).coerceIn(0, 2)
        set(v) = sp.edit().putInt(KEY_CARD_DENSITY, v.coerceIn(0, 2)).apply()

    /** 0 = Bottom (default), 1 = Top (below header). */
    var navBarPosition: Int
        get() = sp.getInt(KEY_NAV_BAR_POS, 0).coerceIn(0, 1)
        set(v) = sp.edit().putInt(KEY_NAV_BAR_POS, v.coerceIn(0, 1)).apply()

    /** 0 = Bottom Right FAB (default), 1 = Bottom Left FAB, 2 = Top Bar Icon. */
    var fabPosition: Int
        get() = sp.getInt(KEY_FAB_POS, 0).coerceIn(0, 2)
        set(v) = sp.edit().putInt(KEY_FAB_POS, v.coerceIn(0, 2)).apply()

    /** 0 = Bottom (default), 1 = Top. */
    var statusStripPosition: Int
        get() = sp.getInt(KEY_STATUS_STRIP_POS, 0).coerceIn(0, 1)
        set(v) = sp.edit().putInt(KEY_STATUS_STRIP_POS, v.coerceIn(0, 1)).apply()

    /** 0 = Standard (L=Prev, R=Next), 1 = Inverted (L=Next, R=Prev), 2 = One-Handed (Both edges = Next). */
    var tapZoneMode: Int
        get() = sp.getInt(KEY_TAP_ZONE_MODE, 0).coerceIn(0, 2)
        set(v) = sp.edit().putInt(KEY_TAP_ZONE_MODE, v.coerceIn(0, 2)).apply()

    /** Continue Reading style: 0 = Floating pill above Add button (default), 1 = Top Card, 2 = Hidden. */
    var continueReadingStyle: Int
        get() {
            if (sp.contains(KEY_CONTINUE_STYLE)) {
                return sp.getInt(KEY_CONTINUE_STYLE, 0).coerceIn(0, 2)
            }
            return if (sp.getBoolean(KEY_SHOW_HERO_CARD, true)) 0 else 2
        }
        set(v) {
            val clamped = v.coerceIn(0, 2)
            sp.edit()
                .putInt(KEY_CONTINUE_STYLE, clamped)
                .putBoolean(KEY_SHOW_HERO_CARD, clamped != 2)
                .apply()
        }

    var showContinueReadingCard: Boolean
        get() = continueReadingStyle == 1
        set(v) { continueReadingStyle = if (v) 1 else 2 }

    /** Use embedded .ttf/.otf fonts inside EPUB files automatically when available. */
    var useBookEmbeddedFonts: Boolean
        get() = sp.getBoolean(KEY_USE_BOOK_FONTS, true)
        set(v) = sp.edit().putBoolean(KEY_USE_BOOK_FONTS, v).apply()

    /** Notify at the start of a book when CSS/EPUB references fonts missing from the file/device. */
    var notifyMissingFonts: Boolean
        get() = sp.getBoolean(KEY_NOTIFY_MISSING_FONTS, true)
        set(v) = sp.edit().putBoolean(KEY_NOTIFY_MISSING_FONTS, v).apply()

    var showGridAuthor: Boolean
        get() = sp.getBoolean(KEY_SHOW_GRID_AUTHOR, true)
        set(v) = sp.edit().putBoolean(KEY_SHOW_GRID_AUTHOR, v).apply()

    var showCoverProgressBadge: Boolean
        get() = sp.getBoolean(KEY_SHOW_COVER_PROGRESS, true)
        set(v) = sp.edit().putBoolean(KEY_SHOW_COVER_PROGRESS, v).apply()

    var showCoverFormatBadge: Boolean
        get() = sp.getBoolean(KEY_SHOW_COVER_FORMAT, false)
        set(v) = sp.edit().putBoolean(KEY_SHOW_COVER_FORMAT, v).apply()

    var showHeaderSubtitle: Boolean
        get() = sp.getBoolean(KEY_SHOW_HEADER_SUBTITLE, true)
        set(v) = sp.edit().putBoolean(KEY_SHOW_HEADER_SUBTITLE, v).apply()

    var libraryGridView: Boolean
        get() = sp.getBoolean(KEY_LIBRARY_GRID, true)
        set(v) = sp.edit().putBoolean(KEY_LIBRARY_GRID, v).apply()

    var sortOrder: SortOrder
        get() = SortOrder.fromOrdinal(sp.getInt(KEY_SORT_ORDER, SortOrder.RECENT.ordinal))
        set(v) = sp.edit().putInt(KEY_SORT_ORDER, v.ordinal).apply()

    var screenBrightness: Float
        get() = sp.getFloat(KEY_BRIGHTNESS, -1f)
        set(v) = sp.edit().putFloat(KEY_BRIGHTNESS, v).apply()

    var showHistoryTab: Boolean
        get() = sp.getBoolean(KEY_SHOW_HISTORY_TAB, true)
        set(v) = sp.edit().putBoolean(KEY_SHOW_HISTORY_TAB, v).apply()

    var activeLibraryId: Long
        get() = sp.getLong(KEY_ACTIVE_LIBRARY_ID, 1L)
        set(v) = sp.edit().putLong(KEY_ACTIVE_LIBRARY_ID, v).apply()

    var followSystemDark: Boolean
        get() = sp.getBoolean(KEY_FOLLOW_SYSTEM_DARK, false)
        set(v) = sp.edit().putBoolean(KEY_FOLLOW_SYSTEM_DARK, v).apply()

    var preferredDarkTheme: ReadingTheme
        get() {
            val t = ReadingTheme.fromOrdinal(sp.getInt(KEY_PREFERRED_DARK, ReadingTheme.SLATE_DARK.ordinal))
            return if (t.isDark) t else ReadingTheme.SLATE_DARK
        }
        set(v) = sp.edit().putInt(KEY_PREFERRED_DARK, v.ordinal).apply()

    var preferredLightTheme: ReadingTheme
        get() {
            val t = ReadingTheme.fromOrdinal(sp.getInt(KEY_PREFERRED_LIGHT, ReadingTheme.PAPER.ordinal))
            return if (!t.isDark) t else ReadingTheme.PAPER
        }
        set(v) = sp.edit().putInt(KEY_PREFERRED_LIGHT, v.ordinal).apply()

    // Saved advanced import filter defaults
    var importFilter: ImportFilter
        get() {
            val fmtsRaw = sp.getString(KEY_IMP_FORMATS, null)
            val fmts = if (fmtsRaw.isNullOrBlank()) {
                BookFormat.entries.toSet()
            } else {
                fmtsRaw.split(',').mapNotNull { runCatching { BookFormat.valueOf(it) }.getOrNull() }.toSet()
                    .ifEmpty { BookFormat.entries.toSet() }
            }
            return ImportFilter(
                formats = fmts,
                minSizeKb = sp.getLong(KEY_IMP_MIN_KB, 0L),
                maxSizeMb = sp.getLong(KEY_IMP_MAX_MB, 0L),
                includeSubfolders = sp.getBoolean(KEY_IMP_SUBFOLDERS, true),
                maxDepth = sp.getInt(KEY_IMP_MAX_DEPTH, 0),
                excludeHidden = sp.getBoolean(KEY_IMP_EXCLUDE_HIDDEN, true),
                excludedFolderKeywords = sp.getString(KEY_IMP_EXCLUDE_KW, "android, cache, temp, thumbnails") ?: "",
                skipDuplicates = sp.getBoolean(KEY_IMP_SKIP_DUPES, true)
            )
        }
        set(v) {
            sp.edit()
                .putString(KEY_IMP_FORMATS, v.formats.joinToString(",") { it.name })
                .putLong(KEY_IMP_MIN_KB, v.minSizeKb)
                .putLong(KEY_IMP_MAX_MB, v.maxSizeMb)
                .putBoolean(KEY_IMP_SUBFOLDERS, v.includeSubfolders)
                .putInt(KEY_IMP_MAX_DEPTH, v.maxDepth)
                .putBoolean(KEY_IMP_EXCLUDE_HIDDEN, v.excludeHidden)
                .putString(KEY_IMP_EXCLUDE_KW, v.excludedFolderKeywords)
                .putBoolean(KEY_IMP_SKIP_DUPES, v.skipDuplicates)
                .apply()
        }

    fun effectiveTheme(context: Context): ReadingTheme {
        if (!followSystemDark) return theme
        val night = (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        return if (night) preferredDarkTheme else preferredLightTheme
    }

    /** Fingerprint of UI layout prefs so MainActivity knows when to rebuild layout on resume. */
    fun uiLayoutFingerprint(context: Context): String =
        "${effectiveTheme(context).ordinal}|$showHistoryTab|$gridColumns|$cardDensity|$navBarPosition|$fabPosition|$continueReadingStyle|$showGridAuthor|$showCoverProgressBadge|$showCoverFormatBadge|$showHeaderSubtitle|$lowRamMode|${engineMode.ordinal}"

    fun exportToJson(): JSONObject = JSONObject().apply {
        put(KEY_ENGINE_MODE, engineMode.ordinal)
        put(KEY_LOW_RAM_MODE, lowRamMode)
        put(KEY_THEME, theme.ordinal)
        put(KEY_FOLLOW_SYSTEM_DARK, followSystemDark)
        put(KEY_PREFERRED_DARK, preferredDarkTheme.ordinal)
        put(KEY_PREFERRED_LIGHT, preferredLightTheme.ordinal)
        put(KEY_FONT_FAMILY, fontFamily.ordinal)
        put(KEY_FONT_SIZE_SP, fontSizeSp.toDouble())
        put(KEY_LINE_SPACING, lineSpacingMult.toDouble())
        put(KEY_MARGIN_H, marginHorizontalDp)
        put(KEY_MARGIN_V, marginVerticalDp)
        put(KEY_PARA_SPACING, paragraphSpacingDp)
        put(KEY_FIRST_INDENT, firstLineIndent)
        put(KEY_JUSTIFY, justifyText)
        put(KEY_BOLD_TEXT, boldText)
        put(KEY_CONTINUOUS_SCROLL, continuousScroll)
        put(KEY_PAGE_TURN_MODE, pageTurnMode.ordinal)
        put(KEY_VOLUME_KEYS, volumeKeysTurnPages)
        put(KEY_KEEP_SCREEN_ON, keepScreenOn)
        put(KEY_IMMERSIVE_FULLSCREEN, immersiveFullscreen)
        put(KEY_SHOW_STATUS_STRIP, showStatusStrip)
        put(KEY_SHOW_PROGRESS_BAR, showProgressBar)
        put(KEY_SHOW_TIME_REMAINING, showTimeRemaining)
        put(KEY_SHOW_CLOCK, showClock)
        put(KEY_SHOW_BATTERY, showBattery)
        put(KEY_AUTO_SCROLL_SPEED, autoScrollSpeedPxPerSec)
        put(KEY_TTS_SPEED, ttsSpeed.toDouble())
        put(KEY_CBZ_RTL_MODE, cbzRtlMode)
        put(KEY_GRID_COLUMNS, gridColumns)
        put(KEY_CARD_DENSITY, cardDensity)
        put(KEY_NAV_BAR_POS, navBarPosition)
        put(KEY_FAB_POS, fabPosition)
        put(KEY_STATUS_STRIP_POS, statusStripPosition)
        put(KEY_TAP_ZONE_MODE, tapZoneMode)
        put(KEY_CONTINUE_STYLE, continueReadingStyle)
        put(KEY_SHOW_HERO_CARD, showContinueReadingCard)
        put(KEY_USE_BOOK_FONTS, useBookEmbeddedFonts)
        put(KEY_NOTIFY_MISSING_FONTS, notifyMissingFonts)
        put(KEY_SHOW_GRID_AUTHOR, showGridAuthor)
        put(KEY_SHOW_COVER_PROGRESS, showCoverProgressBadge)
        put(KEY_SHOW_COVER_FORMAT, showCoverFormatBadge)
        put(KEY_SHOW_HEADER_SUBTITLE, showHeaderSubtitle)
        put(KEY_LIBRARY_GRID, libraryGridView)
        put(KEY_SORT_ORDER, sortOrder.ordinal)
        put(KEY_SHOW_HISTORY_TAB, showHistoryTab)
    }

    fun importFromJson(obj: JSONObject) {
        if (obj.has(KEY_ENGINE_MODE)) engineMode = EngineMode.fromOrdinal(obj.optInt(KEY_ENGINE_MODE, EngineMode.RICH.ordinal))
        if (obj.has(KEY_LOW_RAM_MODE)) lowRamMode = obj.optBoolean(KEY_LOW_RAM_MODE, lowRamMode)
        if (obj.has(KEY_THEME)) theme = ReadingTheme.fromOrdinal(obj.optInt(KEY_THEME, ReadingTheme.PAPER.ordinal))
        if (obj.has(KEY_FOLLOW_SYSTEM_DARK)) followSystemDark = obj.optBoolean(KEY_FOLLOW_SYSTEM_DARK, false)
        if (obj.has(KEY_PREFERRED_DARK)) preferredDarkTheme = ReadingTheme.fromOrdinal(obj.optInt(KEY_PREFERRED_DARK, ReadingTheme.SLATE_DARK.ordinal))
        if (obj.has(KEY_PREFERRED_LIGHT)) preferredLightTheme = ReadingTheme.fromOrdinal(obj.optInt(KEY_PREFERRED_LIGHT, ReadingTheme.PAPER.ordinal))
        if (obj.has(KEY_FONT_FAMILY)) fontFamily = FontFamilyOption.fromOrdinal(obj.optInt(KEY_FONT_FAMILY, FontFamilyOption.SERIF.ordinal))
        if (obj.has(KEY_FONT_SIZE_SP)) fontSizeSp = obj.optDouble(KEY_FONT_SIZE_SP, 18.5).toFloat()
        if (obj.has(KEY_LINE_SPACING)) lineSpacingMult = obj.optDouble(KEY_LINE_SPACING, 1.48).toFloat()
        if (obj.has(KEY_MARGIN_H)) marginHorizontalDp = obj.optInt(KEY_MARGIN_H, 22)
        if (obj.has(KEY_MARGIN_V)) marginVerticalDp = obj.optInt(KEY_MARGIN_V, 20)
        if (obj.has(KEY_PARA_SPACING)) paragraphSpacingDp = obj.optInt(KEY_PARA_SPACING, 10)
        if (obj.has(KEY_FIRST_INDENT)) firstLineIndent = obj.optBoolean(KEY_FIRST_INDENT, true)
        if (obj.has(KEY_JUSTIFY)) justifyText = obj.optBoolean(KEY_JUSTIFY, false)
        if (obj.has(KEY_BOLD_TEXT)) boldText = obj.optBoolean(KEY_BOLD_TEXT, false)
        if (obj.has(KEY_CONTINUOUS_SCROLL)) continuousScroll = obj.optBoolean(KEY_CONTINUOUS_SCROLL, false)
        if (obj.has(KEY_PAGE_TURN_MODE)) pageTurnMode = PageTurnMode.fromOrdinal(obj.optInt(KEY_PAGE_TURN_MODE, PageTurnMode.SLIDE.ordinal))
        if (obj.has(KEY_VOLUME_KEYS)) volumeKeysTurnPages = obj.optBoolean(KEY_VOLUME_KEYS, true)
        if (obj.has(KEY_KEEP_SCREEN_ON)) keepScreenOn = obj.optBoolean(KEY_KEEP_SCREEN_ON, true)
        if (obj.has(KEY_IMMERSIVE_FULLSCREEN)) immersiveFullscreen = obj.optBoolean(KEY_IMMERSIVE_FULLSCREEN, false)
        if (obj.has(KEY_SHOW_STATUS_STRIP)) showStatusStrip = obj.optBoolean(KEY_SHOW_STATUS_STRIP, true)
        if (obj.has(KEY_SHOW_PROGRESS_BAR)) showProgressBar = obj.optBoolean(KEY_SHOW_PROGRESS_BAR, true)
        if (obj.has(KEY_SHOW_TIME_REMAINING)) showTimeRemaining = obj.optBoolean(KEY_SHOW_TIME_REMAINING, true)
        if (obj.has(KEY_SHOW_CLOCK)) showClock = obj.optBoolean(KEY_SHOW_CLOCK, true)
        if (obj.has(KEY_SHOW_BATTERY)) showBattery = obj.optBoolean(KEY_SHOW_BATTERY, true)
        if (obj.has(KEY_AUTO_SCROLL_SPEED)) autoScrollSpeedPxPerSec = obj.optInt(KEY_AUTO_SCROLL_SPEED, 48)
        if (obj.has(KEY_TTS_SPEED)) ttsSpeed = obj.optDouble(KEY_TTS_SPEED, 1.0).toFloat()
        if (obj.has(KEY_CBZ_RTL_MODE)) cbzRtlMode = obj.optBoolean(KEY_CBZ_RTL_MODE, false)
        if (obj.has(KEY_GRID_COLUMNS)) gridColumns = obj.optInt(KEY_GRID_COLUMNS, 0)
        if (obj.has(KEY_CARD_DENSITY)) cardDensity = obj.optInt(KEY_CARD_DENSITY, 1)
        if (obj.has(KEY_NAV_BAR_POS)) navBarPosition = obj.optInt(KEY_NAV_BAR_POS, 0)
        if (obj.has(KEY_FAB_POS)) fabPosition = obj.optInt(KEY_FAB_POS, 0)
        if (obj.has(KEY_STATUS_STRIP_POS)) statusStripPosition = obj.optInt(KEY_STATUS_STRIP_POS, 0)
        if (obj.has(KEY_TAP_ZONE_MODE)) tapZoneMode = obj.optInt(KEY_TAP_ZONE_MODE, 0)
        if (obj.has(KEY_CONTINUE_STYLE)) continueReadingStyle = obj.optInt(KEY_CONTINUE_STYLE, 0)
        else if (obj.has(KEY_SHOW_HERO_CARD)) continueReadingStyle = if (obj.optBoolean(KEY_SHOW_HERO_CARD, true)) 1 else 2
        if (obj.has(KEY_USE_BOOK_FONTS)) useBookEmbeddedFonts = obj.optBoolean(KEY_USE_BOOK_FONTS, true)
        if (obj.has(KEY_NOTIFY_MISSING_FONTS)) notifyMissingFonts = obj.optBoolean(KEY_NOTIFY_MISSING_FONTS, true)
        if (obj.has(KEY_SHOW_GRID_AUTHOR)) showGridAuthor = obj.optBoolean(KEY_SHOW_GRID_AUTHOR, true)
        if (obj.has(KEY_SHOW_COVER_PROGRESS)) showCoverProgressBadge = obj.optBoolean(KEY_SHOW_COVER_PROGRESS, true)
        if (obj.has(KEY_SHOW_COVER_FORMAT)) showCoverFormatBadge = obj.optBoolean(KEY_SHOW_COVER_FORMAT, false)
        if (obj.has(KEY_SHOW_HEADER_SUBTITLE)) showHeaderSubtitle = obj.optBoolean(KEY_SHOW_HEADER_SUBTITLE, true)
        if (obj.has(KEY_LIBRARY_GRID)) libraryGridView = obj.optBoolean(KEY_LIBRARY_GRID, true)
        if (obj.has(KEY_SORT_ORDER)) sortOrder = SortOrder.fromOrdinal(obj.optInt(KEY_SORT_ORDER, SortOrder.RECENT.ordinal))
        if (obj.has(KEY_SHOW_HISTORY_TAB)) showHistoryTab = obj.optBoolean(KEY_SHOW_HISTORY_TAB, true)
    }

    companion object {
        private const val KEY_INIT_DONE = "init_done"
        private const val KEY_ENGINE_MIGRATED_V2 = "engine_migrated_v2"
        private const val KEY_ENGINE_MODE = "engine_mode"
        private const val KEY_LOW_RAM_MODE = "low_ram_mode"
        private const val KEY_THEME = "theme"
        private const val KEY_FOLLOW_SYSTEM_DARK = "follow_system_dark"
        private const val KEY_PREFERRED_DARK = "preferred_dark"
        private const val KEY_PREFERRED_LIGHT = "preferred_light"
        private const val KEY_FONT_FAMILY = "font_family"
        private const val KEY_CUSTOM_FONT_PATH = "custom_font_path"
        private const val KEY_FONT_SIZE_SP = "font_size_sp"
        private const val KEY_LINE_SPACING = "line_spacing"
        private const val KEY_MARGIN_H = "margin_h"
        private const val KEY_MARGIN_V = "margin_v"
        private const val KEY_PARA_SPACING = "para_spacing"
        private const val KEY_FIRST_INDENT = "first_indent"
        private const val KEY_JUSTIFY = "justify"
        private const val KEY_BOLD_TEXT = "bold_text"
        private const val KEY_CONTINUOUS_SCROLL = "continuous_scroll"
        private const val KEY_PAGE_TURN_MODE = "page_turn_mode"
        private const val KEY_VOLUME_KEYS = "volume_keys"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        private const val KEY_IMMERSIVE_FULLSCREEN = "immersive_fullscreen"
        private const val KEY_SHOW_STATUS_STRIP = "show_status_strip"
        private const val KEY_SHOW_PROGRESS_BAR = "show_progress_bar"
        private const val KEY_SHOW_TIME_REMAINING = "show_time_remaining"
        private const val KEY_SHOW_CLOCK = "show_clock"
        private const val KEY_SHOW_BATTERY = "show_battery"
        private const val KEY_AUTO_SCROLL_SPEED = "auto_scroll_speed"
        private const val KEY_TTS_SPEED = "tts_speed"
        private const val KEY_CBZ_RTL_MODE = "cbz_rtl_mode"
        private const val KEY_GRID_COLUMNS = "grid_columns"
        private const val KEY_CARD_DENSITY = "card_density"
        private const val KEY_NAV_BAR_POS = "nav_bar_pos"
        private const val KEY_FAB_POS = "fab_pos"
        private const val KEY_STATUS_STRIP_POS = "status_strip_pos"
        private const val KEY_TAP_ZONE_MODE = "tap_zone_mode"
        private const val KEY_CONTINUE_STYLE = "continue_reading_style"
        private const val KEY_SHOW_HERO_CARD = "show_hero_card"
        private const val KEY_USE_BOOK_FONTS = "use_book_embedded_fonts"
        private const val KEY_NOTIFY_MISSING_FONTS = "notify_missing_fonts"
        private const val KEY_SHOW_GRID_AUTHOR = "show_grid_author"
        private const val KEY_SHOW_COVER_PROGRESS = "show_cover_progress"
        private const val KEY_SHOW_COVER_FORMAT = "show_cover_format"
        private const val KEY_SHOW_HEADER_SUBTITLE = "show_header_subtitle"
        private const val KEY_LIBRARY_GRID = "library_grid"
        private const val KEY_SORT_ORDER = "sort_order"
        private const val KEY_BRIGHTNESS = "brightness"
        private const val KEY_SHOW_HISTORY_TAB = "show_history_tab"
        private const val KEY_ACTIVE_LIBRARY_ID = "active_library_id"
        private const val KEY_IMP_FORMATS = "imp_formats"
        private const val KEY_IMP_MIN_KB = "imp_min_kb"
        private const val KEY_IMP_MAX_MB = "imp_max_mb"
        private const val KEY_IMP_SUBFOLDERS = "imp_subfolders"
        private const val KEY_IMP_MAX_DEPTH = "imp_max_depth"
        private const val KEY_IMP_EXCLUDE_HIDDEN = "imp_exclude_hidden"
        private const val KEY_IMP_EXCLUDE_KW = "imp_exclude_kw"
        private const val KEY_IMP_SKIP_DUPES = "imp_skip_dupes"
    }
}
