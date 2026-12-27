package org.paperlight.ereader.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.paperlight.ereader.PaperlightApp
import org.paperlight.ereader.R
import org.paperlight.ereader.data.EngineMode
import org.paperlight.ereader.data.LocalBackupManager
import org.paperlight.ereader.data.PageTurnMode
import org.paperlight.ereader.data.ReadingTheme
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SettingsActivity : Activity() {

    private enum class Section(val title: String) {
        HOME("Settings"),
        APPEARANCE("Appearance"),
        LIBRARY("Library & Layout"),
        READING("Reading & Controls"),
        PERFORMANCE("Performance & Engine"),
        DATA("Backup & Data")
    }

    private val app by lazy { PaperlightApp.instance }
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var content: LinearLayout
    private var scrollView: ScrollView? = null
    private var currentSection = Section.HOME

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            val savedIdx = savedInstanceState.getInt(STATE_SECTION, 0)
            currentSection = Section.entries.getOrElse(savedIdx) { Section.HOME }
        }
        buildUi(preserveScroll = false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_SECTION, currentSection.ordinal)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (currentSection != Section.HOME) {
            currentSection = Section.HOME
            buildUi(preserveScroll = false)
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun navigateTo(section: Section) {
        currentSection = section
        buildUi(preserveScroll = false)
    }

    private fun buildUi(preserveScroll: Boolean = true) {
        val prevScrollY = if (preserveScroll) scrollView?.scrollY ?: 0 else 0
        val theme = app.prefs.effectiveTheme(this)
        val pad = UiUtils.dp(this, 18f)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.bg)
        }

        // Top Bar
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                UiUtils.dp(this@SettingsActivity, 8f),
                UiUtils.dp(this@SettingsActivity, 12f),
                pad,
                UiUtils.dp(this@SettingsActivity, 8f)
            )
        }
        top.addView(UiUtils.iconButton(this, R.drawable.ic_back, theme.text) {
            if (currentSection != Section.HOME) {
                currentSection = Section.HOME
                buildUi(preserveScroll = false)
            } else {
                finish()
            }
        })
        top.addView(TextView(this).apply {
            text = currentSection.title
            textSize = 21f
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            setTextColor(theme.text)
            setPadding(UiUtils.dp(this@SettingsActivity, 8f), 0, 0, 0)
        })
        root.addView(top)

        // Subtle header divider
        root.addView(View(this).apply {
            setBackgroundColor(theme.divider)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
        })

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            isVerticalScrollBarEnabled = false
        }
        scrollView = scroll

        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, UiUtils.dp(this@SettingsActivity, 12f), pad, UiUtils.dp(this@SettingsActivity, 32f))
        }

        when (currentSection) {
            Section.HOME -> buildHomeSection(theme)
            Section.APPEARANCE -> buildAppearanceSection(theme)
            Section.LIBRARY -> buildLibrarySection(theme)
            Section.READING -> buildReadingSection(theme)
            Section.PERFORMANCE -> buildPerformanceSection(theme)
            Section.DATA -> buildDataSection(theme)
        }

        scroll.addView(content)
        root.addView(scroll)
        setContentView(root)
        UiUtils.applySystemBars(this, theme)
        UiUtils.applySystemBarPadding(root)

        if (preserveScroll && prevScrollY > 0) {
            scroll.post { scroll.scrollTo(0, prevScrollY) }
        }
    }

    // -------------------------------------------------------------------------
    // HOME OVERVIEW
    // -------------------------------------------------------------------------

    private fun buildHomeSection(theme: ReadingTheme) {
        val navGroup = createGroupCard(theme)

        val gridLabel = if (app.prefs.gridColumns == 0) "Auto" else "${app.prefs.gridColumns} cols"
        val navLabel = if (app.prefs.navBarPosition == 0) "Bottom nav" else "Top nav"
        val tapLabel = when (app.prefs.tapZoneMode) {
            1 -> "Inverted taps"
            2 -> "One-handed taps"
            else -> "Standard taps"
        }
        val appearanceSummary = "${theme.displayName} · ${if (app.prefs.followSystemDark) "Follow system" else "Manual"}"
        val librarySummary = "$gridLabel · $navLabel"
        val readingSummary = "${app.prefs.pageTurnMode.label} · $tapLabel"
        val perfSummary = "${app.prefs.engineMode.title} · Low RAM ${if (app.prefs.lowRamMode) "on" else "off"}"
        val dataSummary = "Backup, restore & cleanup"

        navGroup.addView(
            createCategoryRow(
                iconRes = if (theme.isDark) R.drawable.ic_moon else R.drawable.ic_sun,
                title = "Appearance",
                summary = appearanceSummary,
                theme = theme
            ) { navigateTo(Section.APPEARANCE) }
        )
        addDivider(navGroup, theme)
        navGroup.addView(
            createCategoryRow(
                iconRes = R.drawable.ic_library,
                title = "Library & Layout",
                summary = librarySummary,
                theme = theme
            ) { navigateTo(Section.LIBRARY) }
        )
        addDivider(navGroup, theme)
        navGroup.addView(
            createCategoryRow(
                iconRes = R.drawable.ic_text,
                title = "Reading & Controls",
                summary = readingSummary,
                theme = theme
            ) { navigateTo(Section.READING) }
        )
        addDivider(navGroup, theme)
        navGroup.addView(
            createCategoryRow(
                iconRes = R.drawable.ic_settings,
                title = "Performance & Engine",
                summary = perfSummary,
                theme = theme
            ) { navigateTo(Section.PERFORMANCE) }
        )
        addDivider(navGroup, theme)
        navGroup.addView(
            createCategoryRow(
                iconRes = R.drawable.ic_folder,
                title = "Backup & Data",
                summary = dataSummary,
                theme = theme
            ) { navigateTo(Section.DATA) }
        )
        content.addView(navGroup)

        // About card
        addSectionHeader("ABOUT", theme)
        val versionName = runCatching {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull() ?: "2.2.0"

        val aboutCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiUtils.roundedBg(theme.surface, 14f, this@SettingsActivity, theme.divider, 1f)
            setPadding(
                UiUtils.dp(this@SettingsActivity, 16f),
                UiUtils.dp(this@SettingsActivity, 14f),
                UiUtils.dp(this@SettingsActivity, 16f),
                UiUtils.dp(this@SettingsActivity, 14f)
            )
        }
        aboutCard.addView(TextView(this).apply {
            text = "Paperlight eReader v$versionName · Open Source (MIT)"
            textSize = 14f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.text)
        })
        aboutCard.addView(TextView(this).apply {
            text = "Zero third-party runtime dependencies, zero ads, zero analytics, and zero INTERNET permission. Bundles 4 SIL OFL 1.1 serif fonts. Optional storage access is only requested for Scan Whole Device."
            textSize = 12f
            setLineSpacing(0f, 1.35f)
            setTextColor(theme.muted)
            setPadding(0, UiUtils.dp(this@SettingsActivity, 5f), 0, 0)
        })
        content.addView(aboutCard)
    }

    // -------------------------------------------------------------------------
    // APPEARANCE
    // -------------------------------------------------------------------------

    private fun buildAppearanceSection(theme: ReadingTheme) {
        addSectionHeader("DARK MODE", theme)
        val darkGroup = createGroupCard(theme)
        darkGroup.addView(
            createSwitchRow(
                "Follow System Dark Mode",
                "Switch between your preferred light and dark themes automatically.",
                app.prefs.followSystemDark,
                theme
            ) { checked ->
                app.prefs.followSystemDark = checked
                buildUi()
            }
        )
        content.addView(darkGroup)

        addSectionHeader("THEME", theme)
        val swatchGrid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = UiUtils.dp(this@SettingsActivity, 6f)
            }
        }
        val allThemes = ReadingTheme.entries
        for (rowStart in allThemes.indices step 3) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = UiUtils.dp(this@SettingsActivity, 8f)
                }
            }
            for (c in 0 until 3) {
                val t = allThemes.getOrNull(rowStart + c) ?: continue
                val selected = theme == t
                val tile = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    background = UiUtils.roundedBg(
                        t.bg, 12f, this@SettingsActivity,
                        if (selected) theme.accent else t.divider,
                        if (selected) 2.5f else 1f
                    )
                    setPadding(
                        UiUtils.dp(this@SettingsActivity, 8f),
                        UiUtils.dp(this@SettingsActivity, 14f),
                        UiUtils.dp(this@SettingsActivity, 8f),
                        UiUtils.dp(this@SettingsActivity, 14f)
                    )
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (c < 2) rightMargin = UiUtils.dp(this@SettingsActivity, 8f)
                    }
                    setOnClickListener {
                        app.prefs.theme = t
                        if (t.isDark) app.prefs.preferredDarkTheme = t else app.prefs.preferredLightTheme = t
                        buildUi()
                    }
                }
                tile.addView(TextView(this).apply {
                    text = "Aa"
                    textSize = 18f
                    typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
                    setTextColor(t.text)
                })
                tile.addView(TextView(this).apply {
                    text = t.displayName
                    textSize = 11f
                    setTextColor(t.muted)
                    setPadding(0, UiUtils.dp(this@SettingsActivity, 4f), 0, 0)
                })
                row.addView(tile)
            }
            swatchGrid.addView(row)
        }
        content.addView(swatchGrid)
    }

    // -------------------------------------------------------------------------
    // LIBRARY & LAYOUT
    // -------------------------------------------------------------------------

    private fun buildLibrarySection(theme: ReadingTheme) {
        addSectionHeader("BOOKSHELF GRID", theme)
        val gridGroup = createGroupCard(theme)
        gridGroup.addView(
            createSegmentedRow(
                "Columns",
                "Covers per row. Tip: long-press the grid icon on the bookshelf.",
                listOf("Auto" to 0, "2" to 2, "3" to 3, "4" to 4),
                app.prefs.gridColumns,
                theme
            ) { chosen ->
                app.prefs.gridColumns = chosen
                buildUi()
            }
        )
        addDivider(gridGroup, theme)
        gridGroup.addView(
            createSegmentedRow(
                "Card Density",
                "Compact hides titles under covers for more shelf space.",
                listOf("Compact" to 0, "Standard" to 1, "Spacious" to 2),
                app.prefs.cardDensity,
                theme
            ) { chosen ->
                app.prefs.cardDensity = chosen
                buildUi()
            }
        )
        content.addView(gridGroup)

        addSectionHeader("BOOK COVERS", theme)
        val coverGroup = createGroupCard(theme)
        coverGroup.addView(
            createSwitchRow(
                "Show Author on Cards",
                "Display author names below book titles in grid view.",
                app.prefs.showGridAuthor,
                theme
            ) { app.prefs.showGridAuthor = it }
        )
        addDivider(coverGroup, theme)
        coverGroup.addView(
            createSwitchRow(
                "Show Progress Badge",
                "Display reading percentage pill on covers.",
                app.prefs.showCoverProgressBadge,
                theme
            ) { app.prefs.showCoverProgressBadge = it }
        )
        addDivider(coverGroup, theme)
        coverGroup.addView(
            createSwitchRow(
                "Show Format Tag",
                "Display EPUB / PDF / CBZ tag on cover corner.",
                app.prefs.showCoverFormatBadge,
                theme
            ) { app.prefs.showCoverFormatBadge = it }
        )
        content.addView(coverGroup)

        addSectionHeader("NAVIGATION & BUTTONS", theme)
        val navGroup = createGroupCard(theme)
        navGroup.addView(
            createSegmentedRow(
                "Navigation Bar Position",
                "Place Library / Favorites / History tabs at the bottom or top.",
                listOf("Bottom" to 0, "Top" to 1),
                app.prefs.navBarPosition,
                theme
            ) { chosen ->
                app.prefs.navBarPosition = chosen
                buildUi()
            }
        )
        addDivider(navGroup, theme)
        navGroup.addView(
            createSegmentedRow(
                "Add (+) Button Position",
                "Place the Add button at bottom-right, bottom-left, or top bar.",
                listOf("Right" to 0, "Left" to 1, "Top Bar" to 2),
                app.prefs.fabPosition,
                theme
            ) { chosen ->
                app.prefs.fabPosition = chosen
                buildUi()
            }
        )
        addDivider(navGroup, theme)
        navGroup.addView(
            createSegmentedRow(
                "Continue Reading Button",
                "Show as a floating button, a top card, or hide it.",
                listOf("Floating" to 0, "Top Card" to 1, "Hidden" to 2),
                app.prefs.continueReadingStyle,
                theme
            ) { chosen ->
                app.prefs.continueReadingStyle = chosen
                buildUi()
            }
        )
        addDivider(navGroup, theme)
        navGroup.addView(
            createSwitchRow(
                "Show History Tab",
                "Include the reading history tab in the bookshelf.",
                app.prefs.showHistoryTab,
                theme
            ) { app.prefs.showHistoryTab = it }
        )
        content.addView(navGroup)
    }

    // -------------------------------------------------------------------------
    // READING & CONTROLS
    // -------------------------------------------------------------------------

    private fun buildReadingSection(theme: ReadingTheme) {
        addSectionHeader("PAGE TURNING", theme)
        val turnGroup = createGroupCard(theme)
        turnGroup.addView(
            createSegmentedRow(
                "Page Turn Animation",
                "Choose how pages transition while reading.",
                PageTurnMode.entries.map { it.label to it.ordinal },
                app.prefs.pageTurnMode.ordinal,
                theme
            ) { chosen ->
                app.prefs.pageTurnMode = PageTurnMode.entries.getOrElse(chosen) { PageTurnMode.SLIDE }
                buildUi()
            }
        )
        addDivider(turnGroup, theme)
        turnGroup.addView(
            createSegmentedRow(
                "Tap Zones",
                "Standard (Left=Prev, Right=Next), Inverted, or One-Handed (Both=Next).",
                listOf("Standard" to 0, "Inverted" to 1, "One-Hand" to 2),
                app.prefs.tapZoneMode,
                theme
            ) { chosen ->
                app.prefs.tapZoneMode = chosen
                buildUi()
            }
        )
        addDivider(turnGroup, theme)
        turnGroup.addView(
            createSwitchRow(
                "Volume Keys Turn Pages",
                "Use volume up/down buttons to turn pages.",
                app.prefs.volumeKeysTurnPages,
                theme
            ) { app.prefs.volumeKeysTurnPages = it }
        )
        content.addView(turnGroup)

        addSectionHeader("FONTS & SCREEN", theme)
        val screenGroup = createGroupCard(theme)
        screenGroup.addView(
            createSwitchRow(
                "Use Book Embedded Fonts",
                "Apply .ttf / .otf fonts bundled inside EPUB files.",
                app.prefs.useBookEmbeddedFonts,
                theme
            ) { app.prefs.useBookEmbeddedFonts = it }
        )
        addDivider(screenGroup, theme)
        screenGroup.addView(
            createSwitchRow(
                "Notify Missing Book Fonts",
                "Show a notice if a book references missing fonts.",
                app.prefs.notifyMissingFonts,
                theme
            ) { app.prefs.notifyMissingFonts = it }
        )
        addDivider(screenGroup, theme)
        screenGroup.addView(
            createSwitchRow(
                "Keep Screen On",
                "Prevent screen timeout while reading.",
                app.prefs.keepScreenOn,
                theme
            ) { app.prefs.keepScreenOn = it }
        )
        addDivider(screenGroup, theme)
        screenGroup.addView(
            createSwitchRow(
                "Immersive Fullscreen",
                "Hide status and navigation bars while reading; tap center to reveal.",
                app.prefs.immersiveFullscreen,
                theme
            ) { app.prefs.immersiveFullscreen = it }
        )
        content.addView(screenGroup)

        addSectionHeader("STATUS STRIP", theme)
        val statusGroup = createGroupCard(theme)
        statusGroup.addView(
            createSwitchRow(
                "Show Status Strip",
                "Display chapter name, progress, time, clock & battery.",
                app.prefs.showStatusStrip,
                theme
            ) { checked ->
                app.prefs.showStatusStrip = checked
                buildUi()
            }
        )
        addDivider(statusGroup, theme)
        statusGroup.addView(
            createSegmentedRow(
                "Status Strip Position",
                "Place the reader status strip at the bottom or top.",
                listOf("Bottom" to 0, "Top" to 1),
                app.prefs.statusStripPosition,
                theme
            ) { chosen ->
                app.prefs.statusStripPosition = chosen
                buildUi()
            }
        )
        addDivider(statusGroup, theme)
        statusGroup.addView(
            createSwitchRow(
                "Bottom Progress Bar",
                "Show a thin reading progress line along the bottom edge.",
                app.prefs.showProgressBar,
                theme
            ) { app.prefs.showProgressBar = it }
        )
        addDivider(statusGroup, theme)
        statusGroup.addView(
            createSwitchRow(
                "Estimated Reading Time",
                "Show approximate minutes left in the chapter.",
                app.prefs.showTimeRemaining,
                theme
            ) { app.prefs.showTimeRemaining = it }
        )
        addDivider(statusGroup, theme)
        statusGroup.addView(
            createSwitchRow(
                "Show Clock",
                "Include current time in the status strip.",
                app.prefs.showClock,
                theme
            ) { app.prefs.showClock = it }
        )
        addDivider(statusGroup, theme)
        statusGroup.addView(
            createSwitchRow(
                "Show Battery",
                "Include battery percentage in the status strip.",
                app.prefs.showBattery,
                theme
            ) { app.prefs.showBattery = it }
        )
        content.addView(statusGroup)

        addSectionHeader("COMICS & MANGA", theme)
        val cbzGroup = createGroupCard(theme)
        cbzGroup.addView(
            createSwitchRow(
                "CBZ Manga Mode (Right-to-Left)",
                "Reverse tap zones and swipes for right-to-left comics.",
                app.prefs.cbzRtlMode,
                theme
            ) { app.prefs.cbzRtlMode = it }
        )
        content.addView(cbzGroup)
    }

    // -------------------------------------------------------------------------
    // PERFORMANCE & ENGINE
    // -------------------------------------------------------------------------

    private fun buildPerformanceSection(theme: ReadingTheme) {
        addSectionHeader("TEXT RENDERING ENGINE", theme)
        for (mode in EngineMode.entries) {
            val selected = app.prefs.engineMode == mode
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = UiUtils.rippleBg(
                    theme.surface,
                    Color.argb(26, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)),
                    14f,
                    this@SettingsActivity,
                    if (selected) theme.accent else theme.divider
                )
                setPadding(
                    UiUtils.dp(this@SettingsActivity, 14f),
                    UiUtils.dp(this@SettingsActivity, 12f),
                    UiUtils.dp(this@SettingsActivity, 14f),
                    UiUtils.dp(this@SettingsActivity, 12f)
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = UiUtils.dp(this@SettingsActivity, 8f)
                }
                setOnClickListener {
                    app.prefs.engineMode = mode
                    buildUi()
                }
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(TextView(this).apply {
                text = (if (selected) "●  " else "○  ") + mode.title
                textSize = 14.5f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                setTextColor(if (selected) theme.accent else theme.text)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            val badgeBg = when (mode) {
                EngineMode.RICH -> Color.parseColor("#2F5D50")
                EngineMode.WEBVIEW -> Color.parseColor("#8C3B3B")
            }
            row.addView(TextView(this).apply {
                text = mode.badge
                textSize = 9.5f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                setTextColor(Color.WHITE)
                background = UiUtils.roundedBg(badgeBg, 6f, this@SettingsActivity)
                setPadding(
                    UiUtils.dp(this@SettingsActivity, 7f),
                    UiUtils.dp(this@SettingsActivity, 3f),
                    UiUtils.dp(this@SettingsActivity, 7f),
                    UiUtils.dp(this@SettingsActivity, 3f)
                )
            })
            card.addView(row)
            card.addView(TextView(this).apply {
                text = mode.subtitle
                textSize = 12f
                setLineSpacing(0f, 1.3f)
                setTextColor(theme.muted)
                setPadding(0, UiUtils.dp(this@SettingsActivity, 5f), 0, 0)
            })
            content.addView(card)
        }

        addSectionHeader("MEMORY", theme)
        val memGroup = createGroupCard(theme)
        memGroup.addView(
            createSwitchRow(
                "Low RAM Mode",
                "Uses RGB_565 bitmaps, caps cover cache to 6 MB, simplifies text breaks, and forces instant page turns.",
                app.prefs.lowRamMode,
                theme
            ) { checked ->
                app.prefs.lowRamMode = checked
                app.coverCache.syncMaxSize()
                if (checked) {
                    app.prefs.pageTurnMode = PageTurnMode.INSTANT
                    app.coverCache.evictAll()
                }
                buildUi()
            }
        )
        content.addView(memGroup)

        addSectionHeader("DIAGNOSTICS", theme)
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)
        val maxMb = rt.maxMemory() / (1024L * 1024L)
        val booksDirBytes = File(filesDir, "books").walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val coversDirBytes = app.coverCache.coversDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val diagCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiUtils.roundedBg(theme.surface, 14f, this@SettingsActivity, theme.divider, 1f)
            setPadding(
                UiUtils.dp(this@SettingsActivity, 14f),
                UiUtils.dp(this@SettingsActivity, 14f),
                UiUtils.dp(this@SettingsActivity, 14f),
                UiUtils.dp(this@SettingsActivity, 14f)
            )
        }
        diagCard.addView(TextView(this).apply {
            text = """
                App heap used: $usedMb MB / $maxMb MB max
                Device total RAM: ${app.prefs.deviceTotalRamMb} MB${if (app.prefs.isSystemLowRamDevice) " (Low-RAM detected)" else ""}
                Cover cache in RAM: ${app.coverCache.currentSizeKb()} KB
                Stored book copies: ${UiUtils.formatBytes(booksDirBytes)} (zero-copy mode)
                Cover thumbnails: ${UiUtils.formatBytes(coversDirBytes)}
                Active text engine: ${app.prefs.engineMode.title}
            """.trimIndent()
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setLineSpacing(0f, 1.35f)
            setTextColor(theme.muted)
            setPadding(0, 0, 0, UiUtils.dp(this@SettingsActivity, 12f))
        })
        diagCard.addView(createOutlineButton("Clear Image Cache", theme) {
            app.coverCache.evictAll()
            System.gc()
            Toast.makeText(this@SettingsActivity, "Cover cache cleared", Toast.LENGTH_SHORT).show()
            buildUi()
        })
        content.addView(diagCard)
    }

    // -------------------------------------------------------------------------
    // BACKUP & DATA
    // -------------------------------------------------------------------------

    private fun buildDataSection(theme: ReadingTheme) {
        addSectionHeader("BACKUP & RESTORE", theme)
        val backupCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiUtils.roundedBg(theme.surface, 14f, this@SettingsActivity, theme.divider, 1f)
            setPadding(
                UiUtils.dp(this@SettingsActivity, 14f),
                UiUtils.dp(this@SettingsActivity, 14f),
                UiUtils.dp(this@SettingsActivity, 14f),
                UiUtils.dp(this@SettingsActivity, 14f)
            )
        }
        backupCard.addView(TextView(this).apply {
            text = "Offline Local Backup (.json)"
            textSize = 14f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.text)
        })
        backupCard.addView(TextView(this).apply {
            text = "Save or restore libraries, books, progress, favorites, bookmarks, history, and settings locally."
            textSize = 12f
            setLineSpacing(0f, 1.3f)
            setTextColor(theme.muted)
            setPadding(0, UiUtils.dp(this@SettingsActivity, 4f), 0, UiUtils.dp(this@SettingsActivity, 12f))
        })
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        btnRow.addView(TextView(this).apply {
            text = "Export Backup"
            textSize = 12.5f
            gravity = Gravity.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = UiUtils.rippleBg(theme.accent, Color.argb(55, 255, 255, 255), 10f, this@SettingsActivity)
            setPadding(
                UiUtils.dp(this@SettingsActivity, 12f),
                UiUtils.dp(this@SettingsActivity, 10f),
                UiUtils.dp(this@SettingsActivity, 12f),
                UiUtils.dp(this@SettingsActivity, 10f)
            )
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = UiUtils.dp(this@SettingsActivity, 8f)
            }
            setOnClickListener { launchExportBackup() }
        })
        btnRow.addView(TextView(this).apply {
            text = "Restore Backup"
            textSize = 12.5f
            gravity = Gravity.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.accent)
            background = UiUtils.rippleBg(
                Color.TRANSPARENT,
                Color.argb(28, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)),
                10f,
                this@SettingsActivity,
                theme.accent
            )
            setPadding(
                UiUtils.dp(this@SettingsActivity, 12f),
                UiUtils.dp(this@SettingsActivity, 10f),
                UiUtils.dp(this@SettingsActivity, 12f),
                UiUtils.dp(this@SettingsActivity, 10f)
            )
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { launchRestoreBackup() }
        })
        backupCard.addView(btnRow)
        content.addView(backupCard)

        addSectionHeader("CLEANUP", theme)
        val cleanGroup = createGroupCard(theme)
        cleanGroup.addView(
            createActionRow(
                "Clear Image Cache",
                "Frees cached cover thumbnails from memory (${app.coverCache.currentSizeKb()} KB used).",
                theme
            ) {
                app.coverCache.evictAll()
                System.gc()
                Toast.makeText(this@SettingsActivity, "Cover cache cleared", Toast.LENGTH_SHORT).show()
                buildUi()
            }
        )
        addDivider(cleanGroup, theme)
        cleanGroup.addView(
            createActionRow(
                "Clear Reading History",
                "Removes all entries from the reading history tab.",
                theme
            ) {
                UiUtils.themedDialog(this, theme)
                    .setTitle("Clear Reading History?")
                    .setMessage("This removes your reading history log. Your books, favorites, and bookmarks will not be affected.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Clear") { _, _ ->
                        app.db.clearHistory()
                        Toast.makeText(this@SettingsActivity, "Reading history cleared", Toast.LENGTH_SHORT).show()
                    }
                    .show()
            }
        )
        content.addView(cleanGroup)
    }

    // -------------------------------------------------------------------------
    // BACKUP INTENTS
    // -------------------------------------------------------------------------

    private fun launchExportBackup() {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "paperlight-backup-$stamp.json")
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_EXPORT_BACKUP)
        } catch (_: Throwable) {
            Toast.makeText(this, "No document picker available on this device.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchRestoreBackup() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/plain", "application/octet-stream"))
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_RESTORE_BACKUP)
        } catch (_: Throwable) {
            Toast.makeText(this, "No file picker available on this device.", Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return

        when (requestCode) {
            REQ_EXPORT_BACKUP -> {
                Toast.makeText(this, "Exporting backup…", Toast.LENGTH_SHORT).show()
                app.ioExecutor.execute {
                    try {
                        val stats = LocalBackupManager.exportToUri(this, uri, app.db, app.prefs)
                        mainHandler.post {
                            if (isFinishing || isDestroyed) return@post
                            UiUtils.themedDialog(this, app.prefs.effectiveTheme(this))
                                .setTitle("Backup Saved")
                                .setMessage(
                                    "Saved locally:\n" +
                                        "• ${stats.librariesCount} libraries\n" +
                                        "• ${stats.booksCount} books & reading progress\n" +
                                        "• ${stats.bookmarksCount} bookmarks\n" +
                                        "• ${stats.historyCount} history entries\n" +
                                        "• All UI & reader preferences"
                                )
                                .setPositiveButton("OK", null)
                                .show()
                        }
                    } catch (e: Throwable) {
                        mainHandler.post {
                            if (isFinishing || isDestroyed) return@post
                            Toast.makeText(this, "Backup failed: ${e.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            REQ_RESTORE_BACKUP -> {
                Toast.makeText(this, "Restoring backup…", Toast.LENGTH_SHORT).show()
                app.ioExecutor.execute {
                    try {
                        val stats = LocalBackupManager.restoreFromUri(this, uri, app.db, app.prefs)
                        mainHandler.post {
                            if (isFinishing || isDestroyed) return@post
                            buildUi()
                            UiUtils.themedDialog(this, app.prefs.effectiveTheme(this))
                                .setTitle("Backup Restored")
                                .setMessage(
                                    "Restored from local backup:\n" +
                                        "• ${stats.librariesRestored} new libraries\n" +
                                        "• ${stats.booksAdded} books added, ${stats.booksUpdated} updated\n" +
                                        "• ${stats.bookmarksRestored} bookmarks restored\n" +
                                        "• ${stats.historyRestored} history entries restored\n" +
                                        "• Preferences: ${if (stats.prefsRestored) "Restored" else "Unchanged"}"
                                )
                                .setPositiveButton("OK", null)
                                .show()
                        }
                    } catch (e: Throwable) {
                        mainHandler.post {
                            if (isFinishing || isDestroyed) return@post
                            Toast.makeText(this, "Restore failed: ${e.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // UI HELPERS
    // -------------------------------------------------------------------------

    private fun addSectionHeader(title: String, theme: ReadingTheme) {
        content.addView(TextView(this).apply {
            text = title
            textSize = 11f
            letterSpacing = 0.09f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.muted)
            setPadding(
                UiUtils.dp(this@SettingsActivity, 4f),
                UiUtils.dp(this@SettingsActivity, 14f),
                0,
                UiUtils.dp(this@SettingsActivity, 7f)
            )
        })
    }

    private fun createGroupCard(theme: ReadingTheme): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = UiUtils.roundedBg(theme.surface, 14f, this@SettingsActivity, theme.divider, 1f)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = UiUtils.dp(this@SettingsActivity, 4f)
        }
    }

    private fun addDivider(group: LinearLayout, theme: ReadingTheme) {
        group.addView(View(this).apply {
            setBackgroundColor(theme.divider)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                leftMargin = UiUtils.dp(this@SettingsActivity, 14f)
                rightMargin = UiUtils.dp(this@SettingsActivity, 14f)
            }
        })
    }

    private fun createCategoryRow(
        iconRes: Int,
        title: String,
        summary: String,
        theme: ReadingTheme,
        onClick: () -> Unit
    ): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiUtils.rippleBg(
                Color.TRANSPARENT,
                Color.argb(24, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)),
                12f,
                this@SettingsActivity
            )
            setPadding(
                UiUtils.dp(this@SettingsActivity, 14f),
                UiUtils.dp(this@SettingsActivity, 14f),
                UiUtils.dp(this@SettingsActivity, 14f),
                UiUtils.dp(this@SettingsActivity, 14f)
            )
            setOnClickListener { onClick() }
        }
        val iconSize = UiUtils.dp(this, 22f)
        val iconContainer = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            background = UiUtils.roundedBg(
                Color.argb(26, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)),
                10f,
                this@SettingsActivity
            )
            layoutParams = LinearLayout.LayoutParams(UiUtils.dp(this@SettingsActivity, 38f), UiUtils.dp(this@SettingsActivity, 38f)).apply {
                rightMargin = UiUtils.dp(this@SettingsActivity, 12f)
            }
        }
        iconContainer.addView(ImageView(this).apply {
            setImageResource(iconRes)
            setColorFilter(theme.accent)
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
        })
        row.addView(iconContainer)

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        textCol.addView(TextView(this).apply {
            text = title
            textSize = 14.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.text)
        })
        textCol.addView(TextView(this).apply {
            text = summary
            textSize = 12f
            setTextColor(theme.muted)
            setPadding(0, UiUtils.dp(this@SettingsActivity, 2f), 0, 0)
        })
        row.addView(textCol)

        row.addView(TextView(this).apply {
            text = "›"
            textSize = 22f
            setTextColor(theme.muted)
            setPadding(UiUtils.dp(this@SettingsActivity, 8f), 0, UiUtils.dp(this@SettingsActivity, 2f), UiUtils.dp(this@SettingsActivity, 2f))
        })
        return row
    }

    private fun createSegmentedRow(
        title: String,
        subtitle: String,
        options: List<Pair<String, Int>>,
        selectedValue: Int,
        theme: ReadingTheme,
        onSelect: (Int) -> Unit
    ): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                UiUtils.dp(this@SettingsActivity, 14f),
                UiUtils.dp(this@SettingsActivity, 12f),
                UiUtils.dp(this@SettingsActivity, 14f),
                UiUtils.dp(this@SettingsActivity, 12f)
            )
        }
        box.addView(TextView(this).apply {
            text = title
            textSize = 14f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.text)
        })
        box.addView(TextView(this).apply {
            text = subtitle
            textSize = 11.5f
            setLineSpacing(0f, 1.25f)
            setTextColor(theme.muted)
            setPadding(0, UiUtils.dp(this@SettingsActivity, 2f), 0, UiUtils.dp(this@SettingsActivity, 10f))
        })
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        options.forEachIndexed { idx, (label, value) ->
            val sel = value == selectedValue
            row.addView(TextView(this).apply {
                text = label
                textSize = 12f
                gravity = Gravity.CENTER
                typeface = Typeface.create(Typeface.SANS_SERIF, if (sel) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (sel) Color.WHITE else theme.text)
                background = UiUtils.roundedBg(
                    if (sel) theme.accent else theme.bg,
                    9f,
                    this@SettingsActivity,
                    if (sel) 0 else theme.divider,
                    1f
                )
                setPadding(0, UiUtils.dp(this@SettingsActivity, 8f), 0, UiUtils.dp(this@SettingsActivity, 8f))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < options.lastIndex) rightMargin = UiUtils.dp(this@SettingsActivity, 6f)
                }
                setOnClickListener {
                    if (value != selectedValue) onSelect(value)
                }
            })
        }
        box.addView(row)
        return box
    }

    private fun createSwitchRow(
        title: String,
        subtitle: String,
        checked: Boolean,
        theme: ReadingTheme,
        onToggle: (Boolean) -> Unit
    ): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiUtils.rippleBg(
                Color.TRANSPARENT,
                Color.argb(20, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)),
                12f,
                this@SettingsActivity
            )
            setPadding(
                UiUtils.dp(this@SettingsActivity, 14f),
                UiUtils.dp(this@SettingsActivity, 12f),
                UiUtils.dp(this@SettingsActivity, 12f),
                UiUtils.dp(this@SettingsActivity, 12f)
            )
        }
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = UiUtils.dp(this@SettingsActivity, 10f)
            }
        }
        textCol.addView(TextView(this).apply {
            text = title
            textSize = 14f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.text)
        })
        textCol.addView(TextView(this).apply {
            text = subtitle
            textSize = 11.5f
            setLineSpacing(0f, 1.25f)
            setTextColor(theme.muted)
            setPadding(0, UiUtils.dp(this@SettingsActivity, 2f), 0, 0)
        })
        val sw = Switch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, isChecked -> onToggle(isChecked) }
        }
        row.setOnClickListener { sw.toggle() }
        row.addView(textCol)
        row.addView(sw)
        return row
    }

    private fun createActionRow(
        title: String,
        subtitle: String,
        theme: ReadingTheme,
        onClick: () -> Unit
    ): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiUtils.rippleBg(
                Color.TRANSPARENT,
                Color.argb(24, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)),
                12f,
                this@SettingsActivity
            )
            setPadding(
                UiUtils.dp(this@SettingsActivity, 14f),
                UiUtils.dp(this@SettingsActivity, 13f),
                UiUtils.dp(this@SettingsActivity, 14f),
                UiUtils.dp(this@SettingsActivity, 13f)
            )
            setOnClickListener { onClick() }
        }
        row.addView(TextView(this).apply {
            text = title
            textSize = 14f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.accent)
        })
        row.addView(TextView(this).apply {
            text = subtitle
            textSize = 11.5f
            setLineSpacing(0f, 1.25f)
            setTextColor(theme.muted)
            setPadding(0, UiUtils.dp(this@SettingsActivity, 2f), 0, 0)
        })
        return row
    }

    private fun createOutlineButton(
        label: String,
        theme: ReadingTheme,
        onClick: () -> Unit
    ): TextView = TextView(this).apply {
        text = label
        textSize = 12.5f
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        setTextColor(theme.accent)
        background = UiUtils.rippleBg(
            Color.TRANSPARENT,
            Color.argb(26, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)),
            8f,
            this@SettingsActivity,
            theme.accent
        )
        setPadding(
            UiUtils.dp(this@SettingsActivity, 14f),
            UiUtils.dp(this@SettingsActivity, 8f),
            UiUtils.dp(this@SettingsActivity, 14f),
            UiUtils.dp(this@SettingsActivity, 8f)
        )
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        setOnClickListener { onClick() }
    }

    companion object {
        private const val REQ_EXPORT_BACKUP = 3001
        private const val REQ_RESTORE_BACKUP = 3002
        private const val STATE_SECTION = "settings_section"
    }
}
