package org.paperlight.ereader.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import org.paperlight.ereader.PaperlightApp
import org.paperlight.ereader.R
import org.paperlight.ereader.data.Book
import org.paperlight.ereader.data.BookFormat
import org.paperlight.ereader.data.BookImporter
import org.paperlight.ereader.data.HistoryEntry
import org.paperlight.ereader.data.ImportFilter
import org.paperlight.ereader.data.Library
import org.paperlight.ereader.data.ReadingTheme
import org.paperlight.ereader.data.SortOrder
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private enum class NavTab { LIBRARY, FAVORITES, HISTORY }

    private val app by lazy { PaperlightApp.instance }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dateFmt = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault())

    private lateinit var root: FrameLayout
    private lateinit var searchBar: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var libraryChipsScroll: HorizontalScrollView
    private lateinit var libraryChipsRow: LinearLayout
    private lateinit var heroContainer: FrameLayout
    private lateinit var contentContainer: LinearLayout
    private lateinit var viewToggleBtn: ImageView
    private lateinit var sortBtn: ImageView
    private var topAddBtn: ImageView? = null
    private lateinit var fab: LinearLayout
    private lateinit var continueFab: LinearLayout
    private lateinit var bottomNav: LinearLayout
    private lateinit var loadingOverlay: FrameLayout
    private lateinit var loadingLabel: TextView

    private var activeTab = NavTab.LIBRARY
    private var currentQuery = ""
    private val searchDebounce = Runnable { refreshCurrentTab() }
    private var lastLayoutFingerprint = ""
    private var pendingFolderTargetLibId: Long? = null
    private var pendingFolderCreateNew = false
    private var pendingImportFilter: ImportFilter = ImportFilter()
    private val metadataRepairAttempted = HashSet<Long>()
    private val repairRefreshRunnable = Runnable { if (!isFinishing && !isDestroyed) refreshCurrentTab() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        intent?.let { handleIncomingIntent(it) }
    }

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacksAndMessages(null)
    }

    override fun onResume() {
        super.onResume()
        val historySetting = app.prefs.showHistoryTab
        if (!historySetting && activeTab == NavTab.HISTORY) {
            activeTab = NavTab.LIBRARY
        }
        val fp = app.prefs.uiLayoutFingerprint(this)
        if (lastLayoutFingerprint != fp) {
            buildUi()
        }
        refreshCurrentTab()
    }

    private fun buildUi() {
        val theme = app.prefs.effectiveTheme(this)
        lastLayoutFingerprint = app.prefs.uiLayoutFingerprint(this)

        val pad = UiUtils.dp(this, 18f)
        root = FrameLayout(this).apply {
            setBackgroundColor(theme.bg)
        }

        val mainCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Top Header Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, UiUtils.dp(this@MainActivity, 14f), UiUtils.dp(this@MainActivity, 10f), UiUtils.dp(this@MainActivity, 8f))
        }

        val titleStack = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleStack.addView(TextView(this).apply {
            text = "Paperlight"
            textSize = 23f
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            setTextColor(theme.text)
        })
        topBar.addView(titleStack)

        topBar.addView(UiUtils.iconButton(this, R.drawable.ic_search, theme.text, 38f) {
            toggleSearchBar()
        })
        val themeBtn = UiUtils.iconButton(
            this,
            if (theme.isDark) R.drawable.ic_sun else R.drawable.ic_moon,
            theme.text,
            38f
        ) {
            val next = if (theme.isDark) app.prefs.preferredLightTheme else app.prefs.preferredDarkTheme
            app.prefs.followSystemDark = false
            app.prefs.theme = next
            buildUi()
            refreshCurrentTab()
        }
        themeBtn.setOnLongClickListener {
            showThemePickerDialog()
            true
        }
        topBar.addView(themeBtn)
        sortBtn = UiUtils.iconButton(this, R.drawable.ic_sort, theme.text, 38f) {
            showSortDialog()
        }
        topBar.addView(sortBtn)
        viewToggleBtn = UiUtils.iconButton(
            this,
            if (app.prefs.libraryGridView) R.drawable.ic_list else R.drawable.ic_grid,
            theme.text,
            38f
        ) {
            app.prefs.libraryGridView = !app.prefs.libraryGridView
            viewToggleBtn.setImageResource(if (app.prefs.libraryGridView) R.drawable.ic_list else R.drawable.ic_grid)
            refreshCurrentTab()
        }
        viewToggleBtn.setOnLongClickListener {
            showQuickLayoutDialog()
            true
        }
        topBar.addView(viewToggleBtn)
        if (app.prefs.fabPosition == 2) {
            val addBtn = UiUtils.iconButton(this, R.drawable.ic_add, theme.accent, 38f) {
                showAddMenu()
            }
            topAddBtn = addBtn
            topBar.addView(addBtn)
        } else {
            topAddBtn = null
        }
        topBar.addView(UiUtils.iconButton(this, R.drawable.ic_settings, theme.text, 38f) {
            startActivity(Intent(this, SettingsActivity::class.java))
        })
        mainCol.addView(topBar)

        val navAtTop = app.prefs.navBarPosition == 1
        bottomNav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(theme.surface)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiUtils.dp(this@MainActivity, if (navAtTop) 50f else 58f))
        }
        if (navAtTop) {
            mainCol.addView(bottomNav)
            mainCol.addView(View(this).apply {
                setBackgroundColor(theme.divider)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiUtils.dp(this@MainActivity, 1f))
            })
        }

        // Collapsible Search Bar
        searchBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = if (currentQuery.isNotEmpty()) View.VISIBLE else View.GONE
            background = UiUtils.roundedBg(theme.surface, 12f, this@MainActivity, theme.divider, 1f)
            setPadding(UiUtils.dp(this@MainActivity, 14f), 0, UiUtils.dp(this@MainActivity, 6f), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, UiUtils.dp(this@MainActivity, 44f)
            ).apply { setMargins(pad, 0, pad, UiUtils.dp(this@MainActivity, 8f)) }
        }
        searchInput = EditText(this).apply {
            hint = "Search title or author…"
            setText(currentQuery)
            setTextColor(theme.text)
            setHintTextColor(theme.muted)
            background = null
            textSize = 14.5f
            isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {
                    currentQuery = s?.toString() ?: ""
                    mainHandler.removeCallbacks(searchDebounce)
                    mainHandler.postDelayed(searchDebounce, 140L)
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        searchBar.addView(searchInput)
        searchBar.addView(UiUtils.iconButton(this, R.drawable.ic_close, theme.muted, 34f) {
            searchInput.setText("")
            searchBar.visibility = View.GONE
        })
        mainCol.addView(searchBar)

        // Horizontal Library Chips Row (Library tab only)
        libraryChipsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(pad, UiUtils.dp(this@MainActivity, 2f), pad, UiUtils.dp(this@MainActivity, 8f))
            clipToPadding = false
        }
        libraryChipsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        libraryChipsScroll.addView(libraryChipsRow)
        mainCol.addView(libraryChipsScroll)

        // Scrollable Body
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val fabPos = app.prefs.fabPosition
        val contStyle = app.prefs.continueReadingStyle
        val bottomPadDp = when {
            fabPos == 2 && contStyle == 0 -> 84f
            fabPos == 2 -> 24f
            contStyle == 0 -> 136f
            else -> 84f
        }
        val bodyColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, UiUtils.dp(this@MainActivity, 2f), pad, UiUtils.dp(this@MainActivity, bottomPadDp))
        }
        heroContainer = FrameLayout(this)
        contentContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bodyColumn.addView(heroContainer)
        bodyColumn.addView(contentContainer)
        scroll.addView(bodyColumn)
        mainCol.addView(scroll)

        // Divider + Bottom Navigation Bar when positioned at bottom
        if (!navAtTop) {
            mainCol.addView(View(this).apply {
                setBackgroundColor(theme.divider)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiUtils.dp(this@MainActivity, 1f))
            })
            mainCol.addView(bottomNav)
        }

        root.addView(mainCol, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Floating Action Button (+ Add) — supports Bottom-Right, Bottom-Left, or Top-Bar mode
        fab = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiUtils.rippleBg(theme.accent, Color.argb(60, 255, 255, 255), 28f, this@MainActivity)
            elevation = UiUtils.dpF(this@MainActivity, 5f)
            val hp = UiUtils.dp(this@MainActivity, 18f)
            val vp = UiUtils.dp(this@MainActivity, 12f)
            setPadding(hp, vp, hp + UiUtils.dp(this@MainActivity, 2f), vp)
            isClickable = true
            isFocusable = true
            setOnClickListener { showAddMenu() }
        }
        fab.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_add)
            imageTintList = ColorStateList.valueOf(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(UiUtils.dp(this@MainActivity, 20f), UiUtils.dp(this@MainActivity, 20f))
        })
        fab.addView(TextView(this).apply {
            text = "  Add"
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        })
        val fabBottomMargin = UiUtils.dp(this, if (navAtTop) 20f else 72f)
        root.addView(
            fab,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = if (fabPos == 1) (Gravity.BOTTOM or Gravity.START) else (Gravity.BOTTOM or Gravity.END)
                if (fabPos == 1) {
                    setMargins(pad, 0, 0, fabBottomMargin)
                } else {
                    setMargins(0, 0, pad, fabBottomMargin)
                }
            }
        )

        // Compact Floating Continue Reading Pill (positioned directly above the + Add button)
        continueFab = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            background = UiUtils.rippleBg(
                theme.surface,
                Color.argb(36, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)),
                16f,
                this@MainActivity,
                theme.divider
            )
            elevation = UiUtils.dpF(this@MainActivity, 5f)
            setPadding(
                UiUtils.dp(this@MainActivity, 8f),
                UiUtils.dp(this@MainActivity, 6f),
                UiUtils.dp(this@MainActivity, 12f),
                UiUtils.dp(this@MainActivity, 6f)
            )
            isClickable = true
            isFocusable = true
        }
        val contBottomMargin = if (fabPos == 2) fabBottomMargin else (fabBottomMargin + UiUtils.dp(this, 56f))
        root.addView(
            continueFab,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = if (fabPos == 1) (Gravity.BOTTOM or Gravity.START) else (Gravity.BOTTOM or Gravity.END)
                if (fabPos == 1) {
                    setMargins(pad, 0, 0, contBottomMargin)
                } else {
                    setMargins(0, 0, pad, contBottomMargin)
                }
            }
        )

        // Importing Overlay
        loadingOverlay = FrameLayout(this).apply {
            visibility = View.GONE
            setBackgroundColor(Color.argb(120, 0, 0, 0))
            isClickable = true
        }
        val spinnerBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiUtils.roundedBg(theme.surface, 14f, this@MainActivity)
            setPadding(UiUtils.dp(this@MainActivity, 20f), UiUtils.dp(this@MainActivity, 16f), UiUtils.dp(this@MainActivity, 20f), UiUtils.dp(this@MainActivity, 16f))
            elevation = UiUtils.dpF(this@MainActivity, 8f)
        }
        spinnerBox.addView(ProgressBar(this).apply {
            layoutParams = LinearLayout.LayoutParams(UiUtils.dp(this@MainActivity, 24f), UiUtils.dp(this@MainActivity, 24f))
        })
        loadingLabel = TextView(this).apply {
            text = "   Importing…"
            setTextColor(theme.text)
            textSize = 14.5f
        }
        spinnerBox.addView(loadingLabel)
        loadingOverlay.addView(
            spinnerBox,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        )
        root.addView(loadingOverlay)

        setContentView(root)
        UiUtils.applySystemBars(this, theme)
        UiUtils.applySystemBarPadding(root)
    }

    private fun renderBottomNav() {
        val theme = app.prefs.effectiveTheme(this)
        bottomNav.removeAllViews()
        bottomNav.addView(navItem("Library", R.drawable.ic_library, activeTab == NavTab.LIBRARY, theme) {
            activeTab = NavTab.LIBRARY
            refreshCurrentTab()
        })
        bottomNav.addView(navItem("Favorites", R.drawable.ic_heart, activeTab == NavTab.FAVORITES, theme) {
            activeTab = NavTab.FAVORITES
            refreshCurrentTab()
        })
        if (app.prefs.showHistoryTab) {
            bottomNav.addView(navItem("History", R.drawable.ic_history, activeTab == NavTab.HISTORY, theme) {
                activeTab = NavTab.HISTORY
                refreshCurrentTab()
            })
        }
    }

    private fun navItem(
        label: String,
        iconRes: Int,
        selected: Boolean,
        theme: org.paperlight.ereader.data.ReadingTheme,
        onClick: () -> Unit
    ): LinearLayout {
        val tint = if (selected) theme.accent else theme.muted
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = UiUtils.rippleBg(
                Color.TRANSPARENT,
                Color.argb(24, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)),
                10f,
                this@MainActivity
            )
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            addView(ImageView(this@MainActivity).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(tint)
                layoutParams = LinearLayout.LayoutParams(UiUtils.dp(this@MainActivity, 21f), UiUtils.dp(this@MainActivity, 21f))
            })
            addView(TextView(this@MainActivity).apply {
                text = label
                textSize = 11f
                gravity = Gravity.CENTER
                typeface = Typeface.create(Typeface.SANS_SERIF, if (selected) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(tint)
                setPadding(0, UiUtils.dp(this@MainActivity, 2f), 0, 0)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            })
        }
    }

    private fun renderLibraryChips() {
        val theme = app.prefs.effectiveTheme(this)
        val libraries = app.db.getLibraries()
        val counts = app.db.getLibraryBookCounts()
        var activeId = app.prefs.activeLibraryId
        if (libraries.none { it.id == activeId }) {
            activeId = libraries.first().id
            app.prefs.activeLibraryId = activeId
        }
        libraryChipsRow.removeAllViews()
        for (lib in libraries) {
            val selected = lib.id == activeId
            val count = counts[lib.id] ?: 0
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = UiUtils.rippleBg(
                    if (selected) theme.accent else theme.surface,
                    Color.argb(40, if (selected) 255 else Color.red(theme.accent), if (selected) 255 else Color.green(theme.accent), if (selected) 255 else Color.blue(theme.accent)),
                    18f,
                    this@MainActivity,
                    if (selected) 0 else theme.divider
                )
                setPadding(UiUtils.dp(this@MainActivity, 13f), UiUtils.dp(this@MainActivity, 7f), UiUtils.dp(this@MainActivity, 13f), UiUtils.dp(this@MainActivity, 7f))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    rightMargin = UiUtils.dp(this@MainActivity, 8f)
                }
                setOnClickListener {
                    app.prefs.activeLibraryId = lib.id
                    refreshCurrentTab()
                }
                setOnLongClickListener {
                    showLibraryMenu(lib)
                    true
                }
            }
            if (!lib.folderUri.isNullOrEmpty()) {
                chip.addView(ImageView(this).apply {
                    setImageResource(R.drawable.ic_folder)
                    imageTintList = ColorStateList.valueOf(if (selected) Color.WHITE else theme.accent)
                    layoutParams = LinearLayout.LayoutParams(UiUtils.dp(this@MainActivity, 14f), UiUtils.dp(this@MainActivity, 14f)).apply {
                        rightMargin = UiUtils.dp(this@MainActivity, 5f)
                    }
                })
            }
            chip.addView(TextView(this).apply {
                text = "${lib.name} ($count)"
                textSize = 12.5f
                typeface = Typeface.create(Typeface.SANS_SERIF, if (selected) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(if (selected) Color.WHITE else theme.text)
            })
            libraryChipsRow.addView(chip)
        }

        // "+ New" chip
        val addChip = TextView(this).apply {
            text = "+ New"
            textSize = 12.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.accent)
            background = UiUtils.rippleBg(
                Color.TRANSPARENT,
                Color.argb(30, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)),
                18f,
                this@MainActivity,
                theme.accent
            )
            setPadding(UiUtils.dp(this@MainActivity, 12f), UiUtils.dp(this@MainActivity, 7f), UiUtils.dp(this@MainActivity, 12f), UiUtils.dp(this@MainActivity, 7f))
            setOnClickListener { showCreateLibraryDialog() }
        }
        libraryChipsRow.addView(addChip)
    }

    private fun refreshCurrentTab() {
        renderBottomNav()
        heroContainer.removeAllViews()
        contentContainer.removeAllViews()
        val theme = app.prefs.effectiveTheme(this)

        val useTopAdd = app.prefs.fabPosition == 2
        when (activeTab) {
            NavTab.LIBRARY -> {
                libraryChipsScroll.visibility = View.VISIBLE
                sortBtn.visibility = View.VISIBLE
                viewToggleBtn.visibility = View.VISIBLE
                fab.visibility = if (useTopAdd) View.GONE else View.VISIBLE
                topAddBtn?.visibility = if (useTopAdd) View.VISIBLE else View.GONE
                renderLibraryChips()
                renderLibraryTab(theme)
            }
            NavTab.FAVORITES -> {
                libraryChipsScroll.visibility = View.GONE
                sortBtn.visibility = View.VISIBLE
                viewToggleBtn.visibility = View.VISIBLE
                fab.visibility = View.GONE
                continueFab.visibility = View.GONE
                topAddBtn?.visibility = View.GONE
                renderFavoritesTab(theme)
            }
            NavTab.HISTORY -> {
                libraryChipsScroll.visibility = View.GONE
                sortBtn.visibility = View.GONE
                viewToggleBtn.visibility = View.GONE
                fab.visibility = View.GONE
                continueFab.visibility = View.GONE
                topAddBtn?.visibility = View.GONE
                renderHistoryTab(theme)
            }
        }
    }

    private fun renderLibraryTab(theme: org.paperlight.ereader.data.ReadingTheme) {
        val libId = app.prefs.activeLibraryId
        val activeLib = app.db.getLibrary(libId)
        val books = app.db.getAllBooks(app.prefs.sortOrder, currentQuery, libraryId = libId)

        if (books.isEmpty() && currentQuery.isEmpty()) {
            continueFab.visibility = View.GONE
            renderEmptyLibraryState(activeLib, theme)
            return
        }

        val contStyle = app.prefs.continueReadingStyle
        val recent = if (currentQuery.isEmpty() && contStyle != 2) app.db.getMostRecentBook(libId) else null
        if (recent != null && contStyle == 1) {
            continueFab.visibility = View.GONE
            heroContainer.addView(buildHeroCard(recent, theme))
        } else if (recent != null && contStyle == 0) {
            populateContinuePill(recent, theme)
            continueFab.visibility = View.VISIBLE
        } else {
            continueFab.visibility = View.GONE
        }

        // Section row (only shown for search results or folder-linked Rescan action)
        val hasRescan = !activeLib?.folderUri.isNullOrEmpty() && currentQuery.isEmpty()
        if (currentQuery.isNotEmpty() || hasRescan) {
            val headerRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, UiUtils.dp(this@MainActivity, 12f), 0, UiUtils.dp(this@MainActivity, 8f))
            }
            if (currentQuery.isNotEmpty()) {
                headerRow.addView(TextView(this).apply {
                    text = "RESULTS (${books.size})"
                    textSize = 11f
                    letterSpacing = 0.08f
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    setTextColor(theme.muted)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
            } else {
                headerRow.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, 0, 1f)
                })
            }
            if (hasRescan) {
                headerRow.addView(TextView(this).apply {
                    text = "Rescan Folder"
                    textSize = 11.5f
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    setTextColor(theme.accent)
                    setPadding(UiUtils.dp(this@MainActivity, 8f), UiUtils.dp(this@MainActivity, 2f), UiUtils.dp(this@MainActivity, 2f), UiUtils.dp(this@MainActivity, 2f))
                    setOnClickListener {
                        rescanLibraryFolder(activeLib!!)
                    }
                })
            }
            contentContainer.addView(headerRow)
        } else {
            contentContainer.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, UiUtils.dp(this@MainActivity, 10f))
            })
        }

        if (books.isEmpty()) {
            addMutedMessage("No books match \"$currentQuery\".", theme)
            return
        }
        if (app.prefs.libraryGridView) renderGrid(books, theme) else renderList(books, theme)
    }

    private fun renderFavoritesTab(theme: org.paperlight.ereader.data.ReadingTheme) {
        val favs = app.db.getAllBooks(app.prefs.sortOrder, currentQuery, libraryId = null, favoritesOnly = true)
        contentContainer.addView(TextView(this).apply {
            text = "FAVORITES (${favs.size})"
            textSize = 11f
            letterSpacing = 0.08f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.muted)
            setPadding(0, UiUtils.dp(this@MainActivity, 10f), 0, UiUtils.dp(this@MainActivity, 10f))
        })
        if (favs.isEmpty()) {
            renderSimpleEmptyCard(
                R.drawable.ic_heart_outline,
                "No favorites yet",
                "Tap the heart icon on any book or inside the reader to keep your favorites close.",
                theme
            )
            return
        }
        if (app.prefs.libraryGridView) renderGrid(favs, theme) else renderList(favs, theme)
    }

    private fun renderHistoryTab(theme: org.paperlight.ereader.data.ReadingTheme) {
        val entries = app.db.getHistory(currentQuery)
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, UiUtils.dp(this@MainActivity, 10f), 0, UiUtils.dp(this@MainActivity, 8f))
        }
        headerRow.addView(TextView(this).apply {
            text = "READING HISTORY (${entries.size})"
            textSize = 11f
            letterSpacing = 0.08f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.muted)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (entries.isNotEmpty()) {
            headerRow.addView(TextView(this).apply {
                text = "Clear"
                textSize = 12f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                setTextColor(theme.accent)
                setPadding(UiUtils.dp(this@MainActivity, 8f), UiUtils.dp(this@MainActivity, 2f), UiUtils.dp(this@MainActivity, 4f), UiUtils.dp(this@MainActivity, 2f))
                setOnClickListener {
                    UiUtils.themedDialog(this@MainActivity, app.prefs.effectiveTheme(this@MainActivity))
                        .setTitle("Clear reading history?")
                        .setMessage("Your books and reading progress will not be affected.")
                        .setPositiveButton("Clear") { _, _ ->
                            app.db.clearHistory()
                            refreshCurrentTab()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            })
        }
        contentContainer.addView(headerRow)

        if (entries.isEmpty()) {
            renderSimpleEmptyCard(
                R.drawable.ic_history,
                "No reading history",
                "Books you open will show up here. You can hide this tab anytime in Settings.",
                theme
            )
            return
        }

        val todayStart = startOfDayMillis(0)
        val yesterdayStart = startOfDayMillis(-1)
        var lastGroup = ""
        for (entry in entries) {
            val group = when {
                entry.openedAt >= todayStart -> "Today"
                entry.openedAt >= yesterdayStart -> "Yesterday"
                else -> "Earlier"
            }
            if (group != lastGroup) {
                lastGroup = group
                contentContainer.addView(TextView(this).apply {
                    text = group
                    textSize = 12.5f
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    setTextColor(theme.accent)
                    setPadding(0, UiUtils.dp(this@MainActivity, 10f), 0, UiUtils.dp(this@MainActivity, 6f))
                })
            }
            contentContainer.addView(buildHistoryRow(entry, group == "Today" || group == "Yesterday", theme))
        }
    }

    private fun buildHistoryRow(
        entry: HistoryEntry,
        shortTime: Boolean,
        theme: org.paperlight.ereader.data.ReadingTheme
    ): View {
        val book = entry.book
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiUtils.rippleBg(
                theme.surface,
                Color.argb(24, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)),
                12f,
                this@MainActivity,
                theme.divider
            )
            setPadding(UiUtils.dp(this@MainActivity, 10f), UiUtils.dp(this@MainActivity, 10f), UiUtils.dp(this@MainActivity, 6f), UiUtils.dp(this@MainActivity, 10f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiUtils.dp(this@MainActivity, 8f)
            }
            setOnClickListener { openBook(book) }
            setOnLongClickListener { showBookMenu(book, historyId = entry.id); true }
        }
        row.addView(createCoverView(book, 42, 62))
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = UiUtils.dp(this@MainActivity, 12f)
            }
        }
        info.addView(TextView(this).apply {
            text = book.title
            textSize = 14f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.text)
        })
        val pct = (book.progress * 100).toInt().coerceIn(0, 100)
        val whenText = (if (shortTime) timeFmt else dateFmt).format(Date(entry.openedAt))
        info.addView(TextView(this).apply {
            text = "${book.author} · ${book.format.label}"
            textSize = 11.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(theme.muted)
        })
        info.addView(TextView(this).apply {
            text = "Opened $whenText  ·  " + (if (book.finished) "Finished" else "$pct%")
            textSize = 11f
            setTextColor(theme.accent)
            setPadding(0, UiUtils.dp(this@MainActivity, 2f), 0, 0)
        })
        row.addView(info)
        row.addView(UiUtils.iconButton(
            this,
            if (book.isFavorite) R.drawable.ic_heart else R.drawable.ic_heart_outline,
            if (book.isFavorite) Color.parseColor("#C24A4A") else theme.muted,
            36f
        ) {
            app.db.setFavorite(book.id, !book.isFavorite)
            refreshCurrentTab()
        })
        return row
    }

    private fun renderEmptyLibraryState(lib: Library?, theme: org.paperlight.ereader.data.ReadingTheme) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = UiUtils.roundedBg(theme.surface, 18f, this@MainActivity, theme.divider, 1f)
            setPadding(UiUtils.dp(this@MainActivity, 24f), UiUtils.dp(this@MainActivity, 34f), UiUtils.dp(this@MainActivity, 24f), UiUtils.dp(this@MainActivity, 30f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiUtils.dp(this@MainActivity, 20f)
            }
        }
        box.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_app_logo)
            layoutParams = LinearLayout.LayoutParams(UiUtils.dp(this@MainActivity, 64f), UiUtils.dp(this@MainActivity, 64f))
        })
        box.addView(TextView(this).apply {
            text = if (lib == null || lib.id == 1L) getString(R.string.empty_library_title) else "${lib.name} is empty"
            textSize = 20f
            gravity = Gravity.CENTER
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            setTextColor(theme.text)
            setPadding(0, UiUtils.dp(this@MainActivity, 14f), 0, UiUtils.dp(this@MainActivity, 6f))
        })
        box.addView(TextView(this).apply {
            text = getString(R.string.empty_library_subtitle)
            textSize = 13.5f
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.35f)
            setTextColor(theme.muted)
            setPadding(0, 0, 0, UiUtils.dp(this@MainActivity, 20f))
        })
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        btnRow.addView(TextView(this).apply {
            text = "Import Files"
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            background = UiUtils.rippleBg(theme.accent, Color.argb(60, 255, 255, 255), 10f, this@MainActivity)
            setPadding(UiUtils.dp(this@MainActivity, 15f), UiUtils.dp(this@MainActivity, 10f), UiUtils.dp(this@MainActivity, 15f), UiUtils.dp(this@MainActivity, 10f))
            setOnClickListener { openBookPicker() }
        })
        btnRow.addView(TextView(this).apply {
            text = "Import Folder"
            setTextColor(theme.accent)
            textSize = 13f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            background = UiUtils.rippleBg(Color.TRANSPARENT, Color.argb(30, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)), 10f, this@MainActivity, theme.accent)
            setPadding(UiUtils.dp(this@MainActivity, 15f), UiUtils.dp(this@MainActivity, 10f), UiUtils.dp(this@MainActivity, 15f), UiUtils.dp(this@MainActivity, 10f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = UiUtils.dp(this@MainActivity, 10f)
            }
            setOnClickListener { openFolderPicker(targetLibraryId = app.prefs.activeLibraryId, createNewFromFolder = false) }
        })
        box.addView(btnRow)

        if (lib == null || lib.id == 1L) {
            box.addView(TextView(this).apply {
                text = getString(R.string.load_sample)
                textSize = 13f
                setTextColor(theme.muted)
                setPadding(UiUtils.dp(this@MainActivity, 12f), UiUtils.dp(this@MainActivity, 14f), UiUtils.dp(this@MainActivity, 12f), 0)
                setOnClickListener {
                    val sample = BookImporter.createSampleBook(this@MainActivity, app.db, app.prefs.activeLibraryId)
                    refreshCurrentTab()
                    openBook(sample)
                }
            })
        }
        contentContainer.addView(box)
    }

    private fun renderSimpleEmptyCard(iconRes: Int, title: String, subtitle: String, theme: org.paperlight.ereader.data.ReadingTheme) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = UiUtils.roundedBg(theme.surface, 16f, this@MainActivity, theme.divider, 1f)
            setPadding(UiUtils.dp(this@MainActivity, 24f), UiUtils.dp(this@MainActivity, 32f), UiUtils.dp(this@MainActivity, 24f), UiUtils.dp(this@MainActivity, 32f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiUtils.dp(this@MainActivity, 14f)
            }
        }
        box.addView(ImageView(this).apply {
            setImageResource(iconRes)
            imageTintList = ColorStateList.valueOf(theme.muted)
            layoutParams = LinearLayout.LayoutParams(UiUtils.dp(this@MainActivity, 40f), UiUtils.dp(this@MainActivity, 40f))
        })
        box.addView(TextView(this).apply {
            text = title
            textSize = 17f
            gravity = Gravity.CENTER
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            setTextColor(theme.text)
            setPadding(0, UiUtils.dp(this@MainActivity, 12f), 0, UiUtils.dp(this@MainActivity, 6f))
        })
        box.addView(TextView(this).apply {
            text = subtitle
            textSize = 13f
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.35f)
            setTextColor(theme.muted)
        })
        contentContainer.addView(box)
    }

    private fun addMutedMessage(msg: String, theme: org.paperlight.ereader.data.ReadingTheme) {
        contentContainer.addView(TextView(this).apply {
            text = msg
            setTextColor(theme.muted)
            textSize = 14f
            setPadding(0, UiUtils.dp(this@MainActivity, 24f), 0, 0)
        })
    }

    private fun populateContinuePill(book: Book, theme: org.paperlight.ereader.data.ReadingTheme) {
        continueFab.removeAllViews()
        continueFab.setOnClickListener { openBook(book) }
        continueFab.setOnLongClickListener { showBookMenu(book); true }

        // Tiny rounded book cover thumbnail
        continueFab.addView(createCoverView(book, 24, 34))

        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = UiUtils.dp(this@MainActivity, 8f)
            }
        }
        info.addView(TextView(this).apply {
            text = book.title
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = UiUtils.dp(this@MainActivity, 128f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.text)
        })
        val pct = (book.progress * 100).toInt().coerceIn(0, 100)
        info.addView(TextView(this).apply {
            text = if (book.finished) "Finished" else "$pct% · Continue"
            textSize = 10.5f
            maxLines = 1
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.accent)
        })
        continueFab.addView(info)
    }

    private fun buildHeroCard(book: Book, theme: org.paperlight.ereader.data.ReadingTheme): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiUtils.rippleBg(theme.surface, Color.argb(26, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)), 16f, this@MainActivity, theme.divider)
            setPadding(UiUtils.dp(this@MainActivity, 14f), UiUtils.dp(this@MainActivity, 14f), UiUtils.dp(this@MainActivity, 14f), UiUtils.dp(this@MainActivity, 14f))
            elevation = UiUtils.dpF(this@MainActivity, 1.5f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiUtils.dp(this@MainActivity, 4f)
            }
            setOnClickListener { openBook(book) }
            setOnLongClickListener { showBookMenu(book); true }
        }
        card.addView(createCoverView(book, 68, 100))

        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = UiUtils.dp(this@MainActivity, 14f)
            }
        }
        info.addView(TextView(this).apply {
            text = "CONTINUE READING"
            textSize = 10f
            letterSpacing = 0.09f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.accent)
        })
        info.addView(TextView(this).apply {
            text = book.title
            textSize = 16.5f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            setTextColor(theme.text)
            setPadding(0, UiUtils.dp(this@MainActivity, 3f), 0, UiUtils.dp(this@MainActivity, 2f))
        })
        info.addView(TextView(this).apply {
            text = "${book.author} · ${book.format.label}"
            textSize = 12.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(theme.muted)
        })
        val pct = (book.progress * 100).toInt().coerceIn(0, 100)
        val barTrack = FrameLayout(this).apply {
            background = UiUtils.roundedBg(theme.divider, 3f, this@MainActivity)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiUtils.dp(this@MainActivity, 5f)).apply {
                topMargin = UiUtils.dp(this@MainActivity, 10f)
            }
        }
        barTrack.addView(View(this).apply {
            background = UiUtils.roundedBg(theme.accent, 3f, this@MainActivity)
            layoutParams = FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT)
        })
        barTrack.post {
            val fill = barTrack.getChildAt(0)
            fill.layoutParams = FrameLayout.LayoutParams(
                ((barTrack.width * pct) / 100).coerceAtLeast(if (pct > 0) UiUtils.dp(this, 6f) else 0),
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        info.addView(barTrack)
        info.addView(TextView(this).apply {
            text = if (book.finished) "Finished" else "$pct% complete"
            textSize = 11f
            setTextColor(theme.muted)
            setPadding(0, UiUtils.dp(this@MainActivity, 4f), 0, 0)
        })
        card.addView(info)
        return card
    }

    private fun resolveGridColumns(): Int {
        val pref = app.prefs.gridColumns
        if (pref in 2..4) return pref
        return if (resources.configuration.smallestScreenWidthDp >= 600) 4 else 3
    }

    private fun renderGrid(books: List<Book>, theme: org.paperlight.ereader.data.ReadingTheme) {
        val cols = resolveGridColumns()
        val densityMode = app.prefs.cardDensity
        val isCompact = densityMode == 0
        val gapDp = when (densityMode) {
            0 -> 6f
            2 -> 14f
            else -> 10f
        }
        val rowMarginDp = when (densityMode) {
            0 -> 6f
            2 -> 20f
            else -> 16f
        }
        val aspect = when (densityMode) {
            0 -> 1.40f
            2 -> 1.50f
            else -> 1.46f
        }
        val titleSp = when {
            cols >= 4 && densityMode == 0 -> 11f
            densityMode == 0 -> 11.5f
            densityMode == 2 -> 13.5f
            else -> 12.5f
        }
        val authorSp = when (densityMode) {
            0 -> 9.5f
            2 -> 11f
            else -> 10.5f
        }

        val gap = UiUtils.dp(this, gapDp)
        val screenW = resources.displayMetrics.widthPixels - UiUtils.dp(this, 36f)
        val cellW = (screenW - gap * (cols - 1)) / cols
        val coverH = (cellW * aspect).toInt()
        val showProgress = app.prefs.showCoverProgressBadge
        val showFormat = app.prefs.showCoverFormatBadge
        val showAuthor = app.prefs.showGridAuthor

        var idx = 0
        while (idx < books.size) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = UiUtils.dp(this@MainActivity, rowMarginDp)
                }
            }
            for (c in 0 until cols) {
                val book = books.getOrNull(idx + c)
                val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (c < cols - 1) rightMargin = gap
                }
                if (book == null) {
                    row.addView(View(this), lp)
                    continue
                }
                val item = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = lp
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { openBook(book) }
                    setOnLongClickListener { showBookMenu(book); true }
                }
                val coverFrame = FrameLayout(this)
                coverFrame.addView(
                    createCoverView(book, cellW / resources.displayMetrics.density, coverH / resources.displayMetrics.density),
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, coverH)
                )
                if (showFormat) {
                    val fmtTag = TextView(this).apply {
                        text = book.format.label
                        textSize = 8.5f
                        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                        setTextColor(Color.WHITE)
                        background = UiUtils.roundedBg(Color.argb(185, 20, 20, 20), 5f, this@MainActivity)
                        setPadding(UiUtils.dp(this@MainActivity, 5f), UiUtils.dp(this@MainActivity, 2f), UiUtils.dp(this@MainActivity, 5f), UiUtils.dp(this@MainActivity, 2f))
                    }
                    coverFrame.addView(fmtTag, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        gravity = Gravity.TOP or Gravity.START
                        setMargins(UiUtils.dp(this@MainActivity, 5f), UiUtils.dp(this@MainActivity, 5f), 0, 0)
                    })
                }
                if (book.isFavorite) {
                    val heart = ImageView(this).apply {
                        setImageResource(R.drawable.ic_heart)
                        imageTintList = ColorStateList.valueOf(Color.parseColor("#E05A5A"))
                        background = UiUtils.roundedBg(Color.argb(195, 20, 20, 20), 10f, this@MainActivity)
                        setPadding(UiUtils.dp(this@MainActivity, 4f), UiUtils.dp(this@MainActivity, 4f), UiUtils.dp(this@MainActivity, 4f), UiUtils.dp(this@MainActivity, 4f))
                    }
                    coverFrame.addView(heart, FrameLayout.LayoutParams(UiUtils.dp(this@MainActivity, 20f), UiUtils.dp(this@MainActivity, 20f)).apply {
                        gravity = Gravity.TOP or Gravity.END
                        setMargins(0, UiUtils.dp(this@MainActivity, 6f), UiUtils.dp(this@MainActivity, 6f), 0)
                    })
                }
                val pct = (book.progress * 100).toInt().coerceIn(0, 100)
                if (showProgress && pct > 0) {
                    val pill = TextView(this).apply {
                        text = if (book.finished) "✓" else "$pct%"
                        textSize = 9.5f
                        setTextColor(Color.WHITE)
                        background = UiUtils.roundedBg(Color.argb(195, 20, 20, 20), 6f, this@MainActivity)
                        setPadding(UiUtils.dp(this@MainActivity, 6f), UiUtils.dp(this@MainActivity, 2f), UiUtils.dp(this@MainActivity, 6f), UiUtils.dp(this@MainActivity, 2f))
                    }
                    coverFrame.addView(pill, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        gravity = Gravity.BOTTOM or Gravity.END
                        setMargins(0, 0, UiUtils.dp(this@MainActivity, 6f), UiUtils.dp(this@MainActivity, 6f))
                    })
                }
                item.addView(coverFrame)
                if (!isCompact) {
                    item.addView(TextView(this).apply {
                        text = book.title
                        textSize = titleSp
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                        setTextColor(theme.text)
                        setPadding(0, UiUtils.dp(this@MainActivity, 6f), 0, 0)
                    })
                    if (showAuthor) {
                        item.addView(TextView(this).apply {
                            text = book.author
                            textSize = authorSp
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            setTextColor(theme.muted)
                        })
                    }
                }
                row.addView(item)
            }
            contentContainer.addView(row)
            idx += cols
        }
    }

    private fun renderList(books: List<Book>, theme: org.paperlight.ereader.data.ReadingTheme) {
        for (book in books) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = UiUtils.rippleBg(theme.surface, Color.argb(24, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)), 12f, this@MainActivity, theme.divider)
                setPadding(UiUtils.dp(this@MainActivity, 10f), UiUtils.dp(this@MainActivity, 10f), UiUtils.dp(this@MainActivity, 6f), UiUtils.dp(this@MainActivity, 10f))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = UiUtils.dp(this@MainActivity, 8f)
                }
                setOnClickListener { openBook(book) }
                setOnLongClickListener { showBookMenu(book); true }
            }
            row.addView(createCoverView(book, 46, 68))
            val info = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    leftMargin = UiUtils.dp(this@MainActivity, 12f)
                }
            }
            info.addView(TextView(this).apply {
                text = book.title
                textSize = 14.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                setTextColor(theme.text)
            })
            val pct = (book.progress * 100).toInt().coerceIn(0, 100)
            info.addView(TextView(this).apply {
                text = "${book.author} · ${book.format.label} · ${UiUtils.formatBytes(book.fileSizeBytes)}"
                textSize = 11.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(theme.muted)
                setPadding(0, UiUtils.dp(this@MainActivity, 2f), 0, 0)
            })
            info.addView(TextView(this).apply {
                text = if (book.finished) "Finished" else "$pct%"
                textSize = 11f
                setTextColor(theme.accent)
                setPadding(0, UiUtils.dp(this@MainActivity, 2f), 0, 0)
            })
            row.addView(info)
            row.addView(UiUtils.iconButton(
                this,
                if (book.isFavorite) R.drawable.ic_heart else R.drawable.ic_heart_outline,
                if (book.isFavorite) Color.parseColor("#C24A4A") else theme.muted,
                36f
            ) {
                app.db.setFavorite(book.id, !book.isFavorite)
                refreshCurrentTab()
            })
            row.addView(UiUtils.iconButton(this, R.drawable.ic_more, theme.muted, 34f) {
                showBookMenu(book)
            })
            contentContainer.addView(row)
        }
    }

    private fun createCoverView(book: Book, widthDp: Number, heightDp: Number): ImageView {
        val w = UiUtils.dp(this, widthDp.toFloat())
        val h = UiUtils.dp(this, heightDp.toFloat())
        val theme = app.prefs.effectiveTheme(this)
        val iv = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(w, h)
            clipToOutline = true
            // Crisp hairline border instead of per-item elevation shadow (saves 50+ GPU shadow passes/frame!)
            background = UiUtils.roundedBg(theme.divider, 6f, this@MainActivity)
            setImageDrawable(UiUtils.TypoCoverDrawable(book.title, book.author, book.format.label))
        }
        val coverPath = book.coverPath
        if (!coverPath.isNullOrEmpty()) {
            // Fast synchronous RAM hit prevents cover flicker & background executor churn while scrolling!
            val cached = app.coverCache.getFromMemory(coverPath)
            if (cached != null) {
                iv.setImageBitmap(cached)
            } else {
                iv.tag = coverPath
                app.ioExecutor.execute {
                    val bmp = app.coverCache.get(coverPath)
                    if (bmp != null) {
                        mainHandler.post {
                            if (iv.tag == coverPath && !bmp.isRecycled) {
                                iv.setImageBitmap(bmp)
                            }
                        }
                    } else if (book.format == BookFormat.EPUB &&
                        !File(coverPath).exists() &&
                        metadataRepairAttempted.add(book.id)
                    ) {
                        scheduleEpubMetadataRepair(book)
                    }
                }
            }
        } else if (book.format == BookFormat.EPUB &&
            (book.coverPath.isNullOrEmpty() || book.chapterCount <= 1) &&
            metadataRepairAttempted.add(book.id)
        ) {
            // Auto-heal EPUB rows whose initial import failed on an older version
            scheduleEpubMetadataRepair(book)
        }
        return iv
    }

    private fun scheduleEpubMetadataRepair(book: Book) {
        app.ioExecutor.execute {
            try {
                var tempFile: File? = null
                val p = if (org.paperlight.ereader.data.BookSource.isContentUri(book.filePath)) {
                    val pfd = org.paperlight.ereader.data.BookSource.openDirectPfdOrNull(this, book.filePath)
                    if (pfd != null) {
                        val ep = org.paperlight.ereader.parsers.EpubParser(pfd)
                        try {
                            ep.open()
                            ep
                        } catch (_: Throwable) {
                            runCatching { ep.close() }
                            runCatching { pfd.close() }
                            val f = org.paperlight.ereader.data.BookSource.openAsReadableFile(this, book.filePath, book.format) ?: return@execute
                            tempFile = f
                            org.paperlight.ereader.parsers.EpubParser(f).also { it.open() }
                        }
                    } else {
                        val f = org.paperlight.ereader.data.BookSource.openAsReadableFile(this, book.filePath, book.format) ?: return@execute
                        tempFile = f
                        org.paperlight.ereader.parsers.EpubParser(f).also { it.open() }
                    }
                } else {
                    val f = File(book.filePath)
                    if (!f.exists()) return@execute
                    org.paperlight.ereader.parsers.EpubParser(f).also { it.open() }
                }
                try {
                    var newCover = book.coverPath
                    if (newCover.isNullOrBlank() || !File(newCover).exists()) {
                        p.readCoverBytes()?.let { bytes ->
                            if (bytes.isNotEmpty()) {
                                val key = "repaired_${book.id}_${book.fileSizeBytes}"
                                newCover = app.coverCache.saveCoverBytes(key, bytes) ?: newCover
                            }
                        }
                    }
                    val parsedTitle = p.title?.trim()
                    val parsedAuthor = p.author?.trim()
                    val srcStem = book.sourceKey?.substringBeforeLast('.')
                    val newTitle = if (!parsedTitle.isNullOrEmpty() && (book.title.isBlank() || book.title == "Untitled" || book.title == srcStem)) {
                        parsedTitle
                    } else book.title
                    val newAuthor = if (!parsedAuthor.isNullOrEmpty() && (book.author.isBlank() || book.author == "Unknown Author")) {
                        parsedAuthor
                    } else book.author
                    val newChapters = p.chapterCount.coerceAtLeast(book.chapterCount)
                    if (newCover != book.coverPath || newTitle != book.title ||
                        newAuthor != book.author || newChapters != book.chapterCount
                    ) {
                        app.db.updateRepairedMetadata(book.id, newTitle, newAuthor, newCover, newChapters)
                        mainHandler.removeCallbacks(repairRefreshRunnable)
                        mainHandler.postDelayed(repairRefreshRunnable, 150L)
                    }
                } finally {
                    p.close()
                    tempFile?.let { f ->
                        if (f.absolutePath.startsWith(File(cacheDir, "active_book").absolutePath)) {
                            runCatching { f.delete() }
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun toggleSearchBar() {
        if (searchBar.visibility == View.VISIBLE) {
            searchInput.setText("")
            searchBar.visibility = View.GONE
        } else {
            searchBar.visibility = View.VISIBLE
            searchInput.requestFocus()
        }
    }

    private fun showThemePickerDialog() {
        val theme = app.prefs.effectiveTheme(this)
        val themes = ReadingTheme.entries
        val names = themes.map { it.displayName + if (it.isDark) " (Dark)" else " (Light)" }.toTypedArray()
        UiUtils.themedDialog(this, theme)
            .setTitle("Choose Theme")
            .setSingleChoiceItems(names, themes.indexOf(theme).coerceAtLeast(0)) { d, which ->
                val chosen = themes[which]
                app.prefs.followSystemDark = false
                app.prefs.theme = chosen
                if (chosen.isDark) app.prefs.preferredDarkTheme = chosen else app.prefs.preferredLightTheme = chosen
                d.dismiss()
                buildUi()
                refreshCurrentTab()
            }
            .show()
    }

    private fun showAddMenu() {
        val theme = app.prefs.effectiveTheme(this)
        val libName = app.db.getLibrary(app.prefs.activeLibraryId)?.name ?: "Main Library"
        val items = arrayOf(
            "Import Book File(s) → $libName",
            "Import Entire Folder → $libName",
            "Import Everything (Advanced Filters)…",
            "Create New Library from Folder",
            "Create Empty Library"
        )
        UiUtils.themedDialog(this, theme)
            .setTitle("Add to Paperlight")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> openBookPicker()
                    1 -> {
                        pendingImportFilter = ImportFilter()
                        openFolderPicker(targetLibraryId = app.prefs.activeLibraryId, createNewFromFolder = false)
                    }
                    2 -> showAdvancedImportDialog()
                    3 -> {
                        pendingImportFilter = ImportFilter()
                        openFolderPicker(targetLibraryId = null, createNewFromFolder = true)
                    }
                    4 -> showCreateLibraryDialog()
                }
            }
            .show()
    }

    private fun showAdvancedImportDialog() {
        val theme = app.prefs.effectiveTheme(this)
        val saved = app.prefs.importFilter
        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiUtils.dp(this@MainActivity, 20f), UiUtils.dp(this@MainActivity, 10f), UiUtils.dp(this@MainActivity, 20f), UiUtils.dp(this@MainActivity, 8f))
        }

        fun secTitle(t: String) = TextView(this).apply {
            text = t
            textSize = 11f
            letterSpacing = 0.08f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.accent)
            setPadding(0, UiUtils.dp(this@MainActivity, 10f), 0, UiUtils.dp(this@MainActivity, 4f))
        }

        // File types checkboxes (2 rows of 3)
        box.addView(secTitle("FILE TYPES TO INCLUDE"))
        val fmtChecks = HashMap<BookFormat, CheckBox>()
        val fmts = BookFormat.entries
        for (start in fmts.indices step 3) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in 0 until 3) {
                val f = fmts.getOrNull(start + c) ?: continue
                val cb = CheckBox(this).apply {
                    text = f.label
                    isChecked = f in saved.formats
                    setTextColor(theme.text)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                fmtChecks[f] = cb
                row.addView(cb)
            }
            box.addView(row)
        }

        fun themedSpinner(options: Array<String>, selectedIdx: Int): Spinner {
            val ad = object : ArrayAdapter<String>(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, options) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val tv = super.getView(position, convertView, parent) as TextView
                    tv.setTextColor(theme.text)
                    tv.setPadding(UiUtils.dp(this@MainActivity, 8f), UiUtils.dp(this@MainActivity, 10f), UiUtils.dp(this@MainActivity, 8f), UiUtils.dp(this@MainActivity, 10f))
                    return tv
                }
                override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val tv = super.getDropDownView(position, convertView, parent) as TextView
                    tv.setTextColor(theme.text)
                    tv.setBackgroundColor(theme.surface)
                    tv.setPadding(UiUtils.dp(this@MainActivity, 14f), UiUtils.dp(this@MainActivity, 12f), UiUtils.dp(this@MainActivity, 14f), UiUtils.dp(this@MainActivity, 12f))
                    return tv
                }
            }
            return Spinner(this).apply {
                adapter = ad
                setSelection(selectedIdx)
                background = UiUtils.roundedBg(theme.bg, 8f, this@MainActivity, theme.divider, 1f)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = UiUtils.dp(this@MainActivity, 6f)
                }
            }
        }

        // Size limits
        box.addView(secTitle("FILE SIZE LIMITS"))
        val minOptions = arrayOf("Min size: No minimum", "Min size: ≥ 10 KB", "Min size: ≥ 50 KB", "Min size: ≥ 100 KB", "Min size: ≥ 500 KB")
        val minValues = longArrayOf(0L, 10L, 50L, 100L, 500L)
        val minSpinner = themedSpinner(minOptions, minValues.indexOf(saved.minSizeKb).coerceAtLeast(0))
        val maxOptions = arrayOf("Max size: No maximum", "Max size: ≤ 5 MB", "Max size: ≤ 20 MB", "Max size: ≤ 50 MB", "Max size: ≤ 100 MB", "Max size: ≤ 250 MB")
        val maxValues = longArrayOf(0L, 5L, 20L, 50L, 100L, 250L)
        val maxSpinner = themedSpinner(maxOptions, maxValues.indexOf(saved.maxSizeMb).coerceAtLeast(0))
        box.addView(minSpinner)
        box.addView(maxSpinner)

        // Folder depth & exclusions
        box.addView(secTitle("FOLDER OPTIONS"))
        val subCheck = CheckBox(this).apply {
            text = "Include subfolders (recursive)"
            isChecked = saved.includeSubfolders
            setTextColor(theme.text)
        }
        val hiddenCheck = CheckBox(this).apply {
            text = "Skip hidden folders (.thumbnails, .android)"
            isChecked = saved.excludeHidden
            setTextColor(theme.text)
        }
        val dupeCheck = CheckBox(this).apply {
            text = "Skip books already in library"
            isChecked = saved.skipDuplicates
            setTextColor(theme.text)
        }
        val newLibCheck = CheckBox(this).apply {
            text = "Create a new library for imported books"
            isChecked = false
            setTextColor(theme.text)
        }
        box.addView(subCheck)
        val depthOptions = arrayOf("Depth: Unlimited", "Depth: 1 level", "Depth: 2 levels", "Depth: 3 levels")
        val depthValues = intArrayOf(0, 1, 2, 3)
        val depthSpinner = themedSpinner(depthOptions, depthValues.indexOf(saved.maxDepth).coerceAtLeast(0))
        box.addView(depthSpinner)
        box.addView(hiddenCheck)
        box.addView(dupeCheck)
        box.addView(newLibCheck)

        box.addView(secTitle("SKIP FOLDER NAMES (COMMA-SEPARATED)"))
        val excludeInput = EditText(this).apply {
            hint = "e.g. android, cache, temp, thumbnails"
            setText(saved.excludedFolderKeywords)
            setTextColor(theme.text)
            setHintTextColor(theme.muted)
            setSingleLine(true)
        }
        box.addView(excludeInput)
        scroll.addView(box)

        fun collectFilter(): ImportFilter? {
            val chosenFormats = fmtChecks.filterValues { it.isChecked }.keys.toSet()
            if (chosenFormats.isEmpty()) {
                Toast.makeText(this, "Select at least one file type.", Toast.LENGTH_SHORT).show()
                return null
            }
            val filter = ImportFilter(
                formats = chosenFormats,
                minSizeKb = minValues[minSpinner.selectedItemPosition],
                maxSizeMb = maxValues[maxSpinner.selectedItemPosition],
                includeSubfolders = subCheck.isChecked,
                maxDepth = depthValues[depthSpinner.selectedItemPosition],
                excludeHidden = hiddenCheck.isChecked,
                excludedFolderKeywords = excludeInput.text.toString(),
                skipDuplicates = dupeCheck.isChecked
            )
            app.prefs.importFilter = filter
            pendingImportFilter = filter
            return filter
        }

        val dlgHolder = arrayOfNulls<AlertDialog>(1)
        val actionBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiUtils.dp(this@MainActivity, 14f)
            }
        }
        actionBtnRow.addView(TextView(this).apply {
            text = "Pick Folder"
            textSize = 13f
            gravity = Gravity.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.accent)
            background = UiUtils.rippleBg(Color.TRANSPARENT, Color.argb(30, Color.red(theme.accent), Color.green(theme.accent), Color.blue(theme.accent)), 10f, this@MainActivity, theme.accent)
            setPadding(UiUtils.dp(this@MainActivity, 12f), UiUtils.dp(this@MainActivity, 11f), UiUtils.dp(this@MainActivity, 12f), UiUtils.dp(this@MainActivity, 11f))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = UiUtils.dp(this@MainActivity, 8f)
            }
            setOnClickListener {
                if (collectFilter() == null) return@setOnClickListener
                dlgHolder[0]?.dismiss()
                openFolderPicker(
                    targetLibraryId = if (newLibCheck.isChecked) null else app.prefs.activeLibraryId,
                    createNewFromFolder = newLibCheck.isChecked
                )
            }
        })
        actionBtnRow.addView(TextView(this).apply {
            text = "Scan Whole Device"
            textSize = 13f
            gravity = Gravity.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = UiUtils.rippleBg(theme.accent, Color.argb(60, 255, 255, 255), 10f, this@MainActivity)
            setPadding(UiUtils.dp(this@MainActivity, 12f), UiUtils.dp(this@MainActivity, 11f), UiUtils.dp(this@MainActivity, 12f), UiUtils.dp(this@MainActivity, 11f))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f)
            setOnClickListener {
                val filter = collectFilter() ?: return@setOnClickListener
                dlgHolder[0]?.dismiss()
                val targetLibId = if (newLibCheck.isChecked) {
                    val created = app.db.createLibrary("Device Books")
                    app.prefs.activeLibraryId = created
                    created
                } else app.prefs.activeLibraryId
                startWholeDeviceScanWithPermission(targetLibId, filter)
            }
        })
        box.addView(actionBtnRow)

        val dlg = UiUtils.themedDialog(this, theme)
            .setTitle("Import Everything (Advanced)")
            .setView(scroll)
            .setNegativeButton("Cancel", null)
            .create()
        dlgHolder[0] = dlg
        dlg.show()
    }

    private var pendingDeviceScanLibId: Long = 1L

    private fun startWholeDeviceScanWithPermission(libraryId: Long, filter: ImportFilter) {
        pendingDeviceScanLibId = libraryId
        pendingImportFilter = filter
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            if (!android.os.Environment.isExternalStorageManager()) {
                Toast.makeText(this, "Grant All Files Access so Paperlight can scan your device.", Toast.LENGTH_LONG).show()
                try {
                    val i = Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    @Suppress("DEPRECATION")
                    startActivityForResult(i, REQ_ALL_FILES_ACCESS)
                } catch (_: Throwable) {
                    try {
                        @Suppress("DEPRECATION")
                        startActivityForResult(Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION), REQ_ALL_FILES_ACCESS)
                    } catch (_: Throwable) {
                        Toast.makeText(this, "Could not open permission screen. Use Pick Folder instead.", Toast.LENGTH_LONG).show()
                    }
                }
                return
            }
        } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
            val granted = checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!granted) {
                requestPermissions(
                    arrayOf(
                        android.Manifest.permission.READ_EXTERNAL_STORAGE,
                        android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                    ),
                    REQ_PERM_STORAGE
                )
                return
            }
        }
        runWholeDeviceScan(libraryId, filter)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERM_STORAGE) {
            if (grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                runWholeDeviceScan(pendingDeviceScanLibId, pendingImportFilter)
            } else {
                Toast.makeText(this, "Storage permission denied. You can still use Pick Folder.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun runWholeDeviceScan(libraryId: Long, filter: ImportFilter) {
        loadingLabel.text = "   Scanning device…"
        loadingOverlay.visibility = View.VISIBLE
        app.ioExecutor.execute {
            val scan = BookImporter.scanWholeDevice(this, app.db, filter)
            mainHandler.post {
                loadingOverlay.visibility = View.GONE
                showImportSelectionDialog(scan, libraryId)
            }
        }
    }

    private fun showImportSelectionDialog(scan: BookImporter.ScanResult, libraryId: Long) {
        val theme = app.prefs.effectiveTheme(this)
        if (scan.items.isEmpty()) {
            val msg = if (scan.filteredOut > 0) {
                "No new files matched your filters (${scan.filteredOut} filtered or already imported)."
            } else {
                "No supported ebook files found in ${scan.sourceLabel}."
            }
            UiUtils.themedDialog(this, theme)
                .setTitle("Scan Complete")
                .setMessage(msg)
                .setPositiveButton("OK", null)
                .show()
            return
        }

        val checked = BooleanArray(scan.items.size) { idx -> !scan.items[idx].alreadyImported }
        val checkBoxes = ArrayList<CheckBox>(scan.items.size)
        val rootBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiUtils.dp(this@MainActivity, 16f), UiUtils.dp(this@MainActivity, 8f), UiUtils.dp(this@MainActivity, 16f), UiUtils.dp(this@MainActivity, 4f))
        }

        val summaryText = TextView(this).apply {
            text = "Found ${scan.items.size} file(s) in ${scan.sourceLabel}" +
                (if (scan.filteredOut > 0) " · ${scan.filteredOut} filtered/skipped" else "")
            textSize = 12f
            setTextColor(theme.muted)
            setPadding(UiUtils.dp(this@MainActivity, 4f), 0, 0, UiUtils.dp(this@MainActivity, 8f))
        }
        rootBox.addView(summaryText)

        var importBtnRef: TextView? = null
        fun updateImportCount() {
            val count = checked.count { it }
            importBtnRef?.text = "Import Selected ($count)"
            importBtnRef?.isEnabled = count > 0
            importBtnRef?.alpha = if (count > 0) 1f else 0.45f
        }

        // Quick Select All / Clear All bar
        val selRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiUtils.dp(this@MainActivity, 6f)
            }
        }
        selRow.addView(TextView(this).apply {
            text = "Select All"
            textSize = 12.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.accent)
            setPadding(UiUtils.dp(this@MainActivity, 8f), UiUtils.dp(this@MainActivity, 5f), UiUtils.dp(this@MainActivity, 14f), UiUtils.dp(this@MainActivity, 5f))
            setOnClickListener {
                for (i in checked.indices) {
                    checked[i] = true
                    checkBoxes[i].isChecked = true
                }
                updateImportCount()
            }
        })
        selRow.addView(TextView(this).apply {
            text = "Clear All"
            textSize = 12.5f
            setTextColor(theme.muted)
            setPadding(UiUtils.dp(this@MainActivity, 8f), UiUtils.dp(this@MainActivity, 5f), UiUtils.dp(this@MainActivity, 12f), UiUtils.dp(this@MainActivity, 5f))
            setOnClickListener {
                for (i in checked.indices) {
                    checked[i] = false
                    checkBoxes[i].isChecked = false
                }
                updateImportCount()
            }
        })
        rootBox.addView(selRow)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiUtils.dp(this@MainActivity, 320f))
        }
        val listCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scan.items.forEachIndexed { idx, item ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = UiUtils.roundedBg(theme.bg, 10f, this@MainActivity, theme.divider, 1f)
                setPadding(UiUtils.dp(this@MainActivity, 8f), UiUtils.dp(this@MainActivity, 8f), UiUtils.dp(this@MainActivity, 10f), UiUtils.dp(this@MainActivity, 8f))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = UiUtils.dp(this@MainActivity, 6f)
                }
            }
            val cb = CheckBox(this).apply {
                isChecked = checked[idx]
                setOnCheckedChangeListener { _, isChecked ->
                    checked[idx] = isChecked
                    updateImportCount()
                }
            }
            checkBoxes.add(cb)
            row.addView(cb)
            val info = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    leftMargin = UiUtils.dp(this@MainActivity, 4f)
                }
            }
            info.addView(TextView(this).apply {
                text = item.name
                textSize = 13f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                setTextColor(theme.text)
            })
            val meta = buildString {
                append(item.format.label)
                append(" · ")
                append(UiUtils.formatBytes(item.sizeBytes))
                append(" · ")
                append(item.folderLabel)
                if (item.alreadyImported) append(" · Already imported")
            }
            info.addView(TextView(this).apply {
                text = meta
                textSize = 11f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
                setTextColor(if (item.alreadyImported) theme.accent else theme.muted)
            })
            row.setOnClickListener { cb.toggle() }
            row.addView(info)
            listCol.addView(row)
        }
        scroll.addView(listCol)
        rootBox.addView(scroll)

        val dlgHolder = arrayOfNulls<AlertDialog>(1)
        val importBtn = TextView(this).apply {
            textSize = 13.5f
            gravity = Gravity.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = UiUtils.rippleBg(theme.accent, Color.argb(60, 255, 255, 255), 10f, this@MainActivity)
            setPadding(UiUtils.dp(this@MainActivity, 14f), UiUtils.dp(this@MainActivity, 11f), UiUtils.dp(this@MainActivity, 14f), UiUtils.dp(this@MainActivity, 11f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiUtils.dp(this@MainActivity, 10f)
            }
            setOnClickListener {
                val chosen = scan.items.filterIndexed { i, _ -> checked[i] }
                if (chosen.isEmpty()) return@setOnClickListener
                dlgHolder[0]?.dismiss()
                runImportSelected(chosen, libraryId)
            }
        }
        importBtnRef = importBtn
        updateImportCount()
        rootBox.addView(importBtn)

        val dlg = UiUtils.themedDialog(this, theme)
            .setTitle("Select Files to Import")
            .setView(rootBox)
            .setNegativeButton("Cancel", null)
            .create()
        dlgHolder[0] = dlg
        dlg.show()
    }

    private fun runImportSelected(selected: List<BookImporter.DiscoveredBook>, libraryId: Long) {
        loadingLabel.text = "   Importing (0/${selected.size})…"
        loadingOverlay.visibility = View.VISIBLE
        app.ioExecutor.execute {
            val added = BookImporter.importDiscovered(
                context = this,
                selected = selected,
                db = app.db,
                coverCache = app.coverCache,
                lowRam = app.prefs.lowRamMode,
                libraryId = libraryId
            ) { done, total, name ->
                mainHandler.post {
                    loadingLabel.text = "   ($done/$total) ${name.take(18)}"
                }
            }
            mainHandler.post {
                loadingOverlay.visibility = View.GONE
                activeTab = NavTab.LIBRARY
                refreshCurrentTab()
                Toast.makeText(this, "Imported $added of ${selected.size} selected books", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showCreateLibraryDialog() {
        val input = EditText(this).apply {
            hint = "Library name (e.g. Sci-Fi, Study, Manga)"
            setSingleLine(true)
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiUtils.dp(this@MainActivity, 20f), UiUtils.dp(this@MainActivity, 8f), UiUtils.dp(this@MainActivity, 20f), 0)
            addView(input)
        }
        UiUtils.themedDialog(this, app.prefs.effectiveTheme(this))
            .setTitle("New Library")
            .setView(wrap)
            .setPositiveButton("Create") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    val newId = app.db.createLibrary(name)
                    app.prefs.activeLibraryId = newId
                    activeTab = NavTab.LIBRARY
                    refreshCurrentTab()
                }
            }
            .setNeutralButton("Pick Folder") { _, _ ->
                openFolderPicker(targetLibraryId = null, createNewFromFolder = true)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showLibraryMenu(lib: Library) {
        val items = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()

        if (!lib.folderUri.isNullOrEmpty()) {
            items.add("Rescan Linked Folder")
            actions.add { rescanLibraryFolder(lib) }
        }
        items.add("Link / Import Folder")
        actions.add { openFolderPicker(targetLibraryId = lib.id, createNewFromFolder = false) }
        items.add("Rename Library")
        actions.add {
            val et = EditText(this).apply { setText(lib.name); setSingleLine(true) }
            val wrap = LinearLayout(this).apply {
                setPadding(UiUtils.dp(this@MainActivity, 20f), UiUtils.dp(this@MainActivity, 8f), UiUtils.dp(this@MainActivity, 20f), 0)
                addView(et)
            }
            UiUtils.themedDialog(this, app.prefs.effectiveTheme(this))
                .setTitle("Rename Library")
                .setView(wrap)
                .setPositiveButton("Save") { _, _ ->
                    app.db.renameLibrary(lib.id, et.text.toString())
                    refreshCurrentTab()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        if (lib.id != 1L) {
            items.add("Delete Library")
            actions.add {
                UiUtils.themedDialog(this, app.prefs.effectiveTheme(this))
                    .setTitle("Delete \"${lib.name}\"?")
                    .setMessage("Books inside will be moved safely to Main Library.")
                    .setPositiveButton("Delete") { _, _ ->
                        app.db.deleteLibrary(lib.id, 1L)
                        app.prefs.activeLibraryId = 1L
                        refreshCurrentTab()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
        UiUtils.themedDialog(this, app.prefs.effectiveTheme(this))
            .setTitle(lib.name)
            .setItems(items.toTypedArray()) { _, which -> actions[which].invoke() }
            .show()
    }

    private fun showQuickLayoutDialog() {
        val theme = app.prefs.effectiveTheme(this)
        val gridLabel = when (app.prefs.gridColumns) {
            2 -> "2 Columns"
            3 -> "3 Columns"
            4 -> "4 Columns"
            else -> "Auto"
        }
        val densityLabel = when (app.prefs.cardDensity) {
            0 -> "Compact"
            2 -> "Spacious"
            else -> "Standard"
        }
        val navLabel = if (app.prefs.navBarPosition == 1) "Top" else "Bottom"
        val fabLabel = when (app.prefs.fabPosition) {
            1 -> "Bottom Left"
            2 -> "Top Bar"
            else -> "Bottom Right"
        }
        val contLabel = when (app.prefs.continueReadingStyle) {
            1 -> "Top Card"
            2 -> "Hidden"
            else -> "Floating"
        }
        val items = arrayOf(
            "Grid Columns: $gridLabel",
            "Card Density: $densityLabel",
            "Continue Button: $contLabel",
            "Navigation Bar: $navLabel",
            "Add (+) Button: $fabLabel",
            "More UI & Backup Settings…"
        )
        UiUtils.themedDialog(this, theme)
            .setTitle("Customize Layout")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        val opts = arrayOf("Auto (3 Phone / 4 Tablet)", "2 Columns", "3 Columns", "4 Columns")
                        val vals = intArrayOf(0, 2, 3, 4)
                        val cur = vals.indexOf(app.prefs.gridColumns).coerceAtLeast(0)
                        UiUtils.themedDialog(this, theme)
                            .setTitle("Grid Columns")
                            .setSingleChoiceItems(opts, cur) { d, i ->
                                app.prefs.gridColumns = vals[i]
                                d.dismiss()
                                buildUi()
                                refreshCurrentTab()
                            }.show()
                    }
                    1 -> {
                        val opts = arrayOf("Compact (No Titles)", "Standard", "Spacious")
                        UiUtils.themedDialog(this, theme)
                            .setTitle("Card Density")
                            .setSingleChoiceItems(opts, app.prefs.cardDensity.coerceIn(0, 2)) { d, i ->
                                app.prefs.cardDensity = i
                                d.dismiss()
                                buildUi()
                                refreshCurrentTab()
                            }.show()
                    }
                    2 -> {
                        val opts = arrayOf("Floating (Above Add)", "Top Card (Classic)", "Hidden")
                        UiUtils.themedDialog(this, theme)
                            .setTitle("Continue Reading Button")
                            .setSingleChoiceItems(opts, app.prefs.continueReadingStyle.coerceIn(0, 2)) { d, i ->
                                app.prefs.continueReadingStyle = i
                                d.dismiss()
                                buildUi()
                                refreshCurrentTab()
                            }.show()
                    }
                    3 -> {
                        app.prefs.navBarPosition = if (app.prefs.navBarPosition == 1) 0 else 1
                        buildUi()
                        refreshCurrentTab()
                    }
                    4 -> {
                        app.prefs.fabPosition = (app.prefs.fabPosition + 1) % 3
                        buildUi()
                        refreshCurrentTab()
                    }
                    5 -> startActivity(Intent(this, SettingsActivity::class.java))
                }
            }
            .show()
    }

    private fun showSortDialog() {
        val options = SortOrder.entries.map { it.label }.toTypedArray()
        UiUtils.themedDialog(this, app.prefs.effectiveTheme(this))
            .setTitle("Sort Books")
            .setSingleChoiceItems(options, app.prefs.sortOrder.ordinal) { d, which ->
                app.prefs.sortOrder = SortOrder.fromOrdinal(which)
                d.dismiss()
                refreshCurrentTab()
            }
            .show()
    }

    private fun showBookMenu(book: Book, historyId: Long? = null) {
        val items = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()

        items.add("Open Book"); actions.add { openBook(book) }
        items.add("Book Information"); actions.add { showBookInfoDialog(book) }
        items.add(if (book.isFavorite) "Remove from Favorites" else "Add to Favorites")
        actions.add {
            app.db.setFavorite(book.id, !book.isFavorite)
            refreshCurrentTab()
        }
        items.add(if (book.finished) "Mark as Unfinished" else "Mark as Finished")
        actions.add {
            app.db.setFinished(book.id, !book.finished)
            refreshCurrentTab()
        }
        items.add("Move to Library…")
        actions.add { showMoveBookDialog(book) }
        items.add("Edit Title & Author")
        actions.add { showEditDialog(book) }
        if (historyId != null) {
            items.add("Remove from History")
            actions.add {
                app.db.deleteHistoryEntry(historyId)
                refreshCurrentTab()
            }
        }
        items.add("Remove from Library")
        actions.add {
            val theme = app.prefs.effectiveTheme(this)
            val isPrivateCopy = org.paperlight.ereader.data.BookSource.isAppPrivateCopy(this, book.filePath)
            val wrap = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(UiUtils.dp(this@MainActivity, 20f), UiUtils.dp(this@MainActivity, 10f), UiUtils.dp(this@MainActivity, 20f), 0)
            }
            wrap.addView(TextView(this).apply {
                text = "Removes \"${book.title}\" from Paperlight."
                textSize = 13.5f
                setTextColor(theme.text)
                setPadding(0, 0, 0, UiUtils.dp(this@MainActivity, 8f))
            })
            val deleteOrigCb = CheckBox(this).apply {
                text = if (isPrivateCopy) "Also delete Paperlight's stored copy" else "Also delete the original file from storage"
                isChecked = false
                setTextColor(theme.text)
            }
            wrap.addView(deleteOrigCb)
            UiUtils.themedDialog(this, theme)
                .setTitle("Remove from library?")
                .setView(wrap)
                .setPositiveButton("Remove") { _, _ ->
                    app.db.deleteBook(book.id)
                    if (deleteOrigCb.isChecked) {
                        val deleted = deleteBookFile(book.filePath)
                        if (!deleted) {
                            Toast.makeText(this, "Removed from library (could not delete original file).", Toast.LENGTH_LONG).show()
                        }
                    }
                    try { book.coverPath?.let { File(it).delete() } } catch (_: Throwable) {}
                    refreshCurrentTab()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        UiUtils.themedDialog(this, app.prefs.effectiveTheme(this))
            .setTitle(book.title)
            .setItems(items.toTypedArray()) { _, which -> actions[which].invoke() }
            .show()
    }

    private fun showBookInfoDialog(book: Book) {
        val theme = app.prefs.effectiveTheme(this)
        val libName = app.db.getLibrary(book.libraryId)?.name ?: "Main Library"
        val bmCount = app.db.getBookmarks(book.id).size
        val pct = (book.progress * 100f).toInt().coerceIn(0, 100)
        val unitLabel = if (book.format == BookFormat.PDF || book.format == BookFormat.CBZ) "pages" else "chapters"
        val addedStr = SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).format(Date(book.addedAt))
        val lastReadStr = if (book.lastReadAt > 0L) dateFmt.format(Date(book.lastReadAt)) else "Not opened yet"

        val rootBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(theme.surface)
        }

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiUtils.dp(this@MainActivity, 18f), UiUtils.dp(this@MainActivity, 16f), UiUtils.dp(this@MainActivity, 18f), UiUtils.dp(this@MainActivity, 12f))
        }

        // Top Header: Cover + Title + Author + Format Pill
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiUtils.dp(this@MainActivity, 12f)
            }
        }
        topRow.addView(createCoverView(book, 56, 82))
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = UiUtils.dp(this@MainActivity, 12f)
            }
        }
        titleCol.addView(TextView(this).apply {
            text = book.title
            textSize = 15.5f
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            setTextColor(theme.text)
        })
        titleCol.addView(TextView(this).apply {
            text = book.author
            textSize = 12.5f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(theme.muted)
            setPadding(0, UiUtils.dp(this@MainActivity, 3f), 0, UiUtils.dp(this@MainActivity, 5f))
        })
        val badgeText = buildString {
            append(book.format.label)
            if (book.isFavorite) append("  ·  ★ Favorite")
            if (book.finished) append("  ·  Finished")
        }
        titleCol.addView(TextView(this).apply {
            text = badgeText
            textSize = 10.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.accent)
        })
        topRow.addView(titleCol)
        body.addView(topRow)

        fun addMetaRow(target: LinearLayout, label: String, value: String) {
            if (value.isBlank()) return
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, UiUtils.dp(this@MainActivity, 3f), 0, UiUtils.dp(this@MainActivity, 3f))
            }
            r.addView(TextView(this).apply {
                text = label
                textSize = 11.5f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                setTextColor(theme.muted)
                layoutParams = LinearLayout.LayoutParams(UiUtils.dp(this@MainActivity, 86f), ViewGroup.LayoutParams.WRAP_CONTENT)
            })
            r.addView(TextView(this).apply {
                text = value
                textSize = 12f
                setTextColor(theme.text)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            target.addView(r)
        }

        val metaBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        addMetaRow(metaBox, "Library", libName)
        addMetaRow(metaBox, "File Size", UiUtils.formatBytes(book.fileSizeBytes))
        addMetaRow(metaBox, "Length", "${book.chapterCount} $unitLabel")
        addMetaRow(metaBox, "Bookmarks", "$bmCount saved")
        addMetaRow(metaBox, "Added", addedStr)
        addMetaRow(metaBox, "Last Read", lastReadStr)
        val displayPath = if (book.filePath.startsWith("content://")) {
            Uri.decode(book.filePath.substringAfterLast('/'))
        } else {
            book.filePath
        }
        addMetaRow(metaBox, "Source", displayPath)
        body.addView(metaBox)

        // Placeholder container for async EPUB metadata (Publisher, Language, Embedded Fonts, Description)
        val extraMetaBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(extraMetaBox)

        scroll.addView(body)
        rootBox.addView(scroll)

        // Compact bottom progress bar + percentage indicator (minimal vertical footprint)
        rootBox.addView(View(this).apply {
            setBackgroundColor(theme.divider)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiUtils.dp(this@MainActivity, 1f))
        })
        val progressFooter = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(theme.bg)
            setPadding(UiUtils.dp(this@MainActivity, 18f), UiUtils.dp(this@MainActivity, 9f), UiUtils.dp(this@MainActivity, 18f), UiUtils.dp(this@MainActivity, 9f))
        }
        val barTrack = FrameLayout(this).apply {
            background = UiUtils.roundedBg(theme.divider, 3f, this@MainActivity)
            layoutParams = LinearLayout.LayoutParams(0, UiUtils.dp(this@MainActivity, 5f), 1f).apply {
                rightMargin = UiUtils.dp(this@MainActivity, 10f)
            }
        }
        val barFill = View(this).apply {
            background = UiUtils.roundedBg(theme.accent, 3f, this@MainActivity)
            layoutParams = FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        barTrack.addView(barFill)
        barTrack.post {
            val targetW = ((barTrack.width * pct) / 100).coerceAtLeast(if (pct > 0) UiUtils.dp(this, 5f) else 0)
            barFill.layoutParams = FrameLayout.LayoutParams(targetW, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        progressFooter.addView(barTrack)
        val posShort = if (book.chapterCount > 1) {
            val cur = (book.currentChapter + 1).coerceIn(1, book.chapterCount)
            val prefix = if (book.format == BookFormat.PDF || book.format == BookFormat.CBZ) "P" else "Ch"
            "$pct% · $prefix $cur/${book.chapterCount}"
        } else {
            "$pct%"
        }
        progressFooter.addView(TextView(this).apply {
            text = if (book.finished) "100% · Done" else posShort
            textSize = 11.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setTextColor(theme.accent)
        })
        rootBox.addView(progressFooter)

        val dlg = UiUtils.themedDialog(this, theme)
            .setView(rootBox)
            .setPositiveButton("Open") { _, _ -> openBook(book) }
            .setNegativeButton("Close", null)
            .create()
        dlg.show()

        // Enrich with EPUB embedded metadata & fonts asynchronously without blocking dialog open
        if (book.format == BookFormat.EPUB) {
            app.ioExecutor.execute {
                try {
                    var tempFile: File? = null
                    val p = if (org.paperlight.ereader.data.BookSource.isContentUri(book.filePath)) {
                        val pfd = org.paperlight.ereader.data.BookSource.openDirectPfdOrNull(this, book.filePath)
                        if (pfd != null) {
                            val ep = org.paperlight.ereader.parsers.EpubParser(pfd)
                            try {
                                ep.open()
                                ep
                            } catch (_: Throwable) {
                                runCatching { ep.close() }
                                runCatching { pfd.close() }
                                val f = org.paperlight.ereader.data.BookSource.openAsReadableFile(this, book.filePath, book.format) ?: return@execute
                                tempFile = f
                                org.paperlight.ereader.parsers.EpubParser(f).also { it.open() }
                            }
                        } else {
                            val f = org.paperlight.ereader.data.BookSource.openAsReadableFile(this, book.filePath, book.format) ?: return@execute
                            tempFile = f
                            org.paperlight.ereader.parsers.EpubParser(f).also { it.open() }
                        }
                    } else {
                        val f = File(book.filePath)
                        if (!f.exists()) return@execute
                        org.paperlight.ereader.parsers.EpubParser(f).also { it.open() }
                    }
                    try {
                        val meta = p.readMetadata()
                        val fonts = p.inspectFonts()
                        mainHandler.post {
                            if (isFinishing || isDestroyed || !dlg.isShowing) return@post
                            for ((k, v) in meta) {
                                if (k == "Description") continue
                                addMetaRow(extraMetaBox, k, v)
                            }
                            if (fonts.embeddedFonts.isNotEmpty()) {
                                val fNames = fonts.embeddedFonts.map { it.familyName }.distinct().take(3).joinToString(", ")
                                addMetaRow(extraMetaBox, "Fonts", "$fNames (${fonts.embeddedFonts.size})")
                            }
                            val desc = meta["Description"]
                            if (!desc.isNullOrBlank()) {
                                extraMetaBox.addView(TextView(this@MainActivity).apply {
                                    text = desc
                                    textSize = 11.5f
                                    setLineSpacing(0f, 1.3f)
                                    setTextColor(theme.muted)
                                    setPadding(0, UiUtils.dp(this@MainActivity, 8f), 0, 0)
                                })
                            }
                        }
                    } finally {
                        p.close()
                        tempFile?.let { f ->
                            if (f.absolutePath.startsWith(File(cacheDir, "active_book").absolutePath)) {
                                runCatching { f.delete() }
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun showMoveBookDialog(book: Book) {
        val libs = app.db.getLibraries()
        val names = libs.map { it.name }.toTypedArray()
        val curIdx = libs.indexOfFirst { it.id == book.libraryId }.coerceAtLeast(0)
        UiUtils.themedDialog(this, app.prefs.effectiveTheme(this))
            .setTitle("Move to Library")
            .setSingleChoiceItems(names, curIdx) { d, which ->
                app.db.moveBookToLibrary(book.id, libs[which].id)
                d.dismiss()
                refreshCurrentTab()
                Toast.makeText(this, "Moved to ${libs[which].name}", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun showEditDialog(book: Book) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiUtils.dp(this@MainActivity, 20f), UiUtils.dp(this@MainActivity, 10f), UiUtils.dp(this@MainActivity, 20f), 0)
        }
        val titleEt = EditText(this).apply { hint = "Title"; setText(book.title) }
        val authorEt = EditText(this).apply { hint = "Author"; setText(book.author) }
        box.addView(titleEt)
        box.addView(authorEt)
        UiUtils.themedDialog(this, app.prefs.effectiveTheme(this))
            .setTitle("Edit Book Info")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                app.db.updateMetadata(book.id, titleEt.text.toString(), authorEt.text.toString())
                refreshCurrentTab()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openBookPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf(
                    "application/epub+zip",
                    "application/pdf",
                    "application/x-cbz",
                    "application/vnd.comicbook+zip",
                    "text/plain",
                    "text/markdown",
                    "application/x-fictionbook+xml",
                    "application/octet-stream"
                )
            )
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_PICK_BOOK)
        } catch (_: Throwable) {
            Toast.makeText(this, "No file picker found.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openFolderPicker(targetLibraryId: Long?, createNewFromFolder: Boolean) {
        pendingFolderTargetLibId = targetLibraryId
        pendingFolderCreateNew = createNewFromFolder
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_PICK_FOLDER)
        } catch (_: Throwable) {
            Toast.makeText(this, "Folder picker not available.", Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_ALL_FILES_ACCESS) {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R &&
                android.os.Environment.isExternalStorageManager()
            ) {
                runWholeDeviceScan(pendingDeviceScanLibId, pendingImportFilter)
            } else {
                Toast.makeText(this, "All files access not granted. You can still use Pick Folder.", Toast.LENGTH_LONG).show()
            }
            return
        }
        if (resultCode != RESULT_OK || data == null) return
        when (requestCode) {
            REQ_PICK_BOOK -> {
                val uris = ArrayList<Uri>()
                data.clipData?.let { clip ->
                    for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri)
                } ?: data.data?.let { uris.add(it) }
                if (uris.isNotEmpty()) importUris(uris)
            }
            REQ_PICK_FOLDER -> {
                val treeUri = data.data ?: return
                try {
                    contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Throwable) {
                }
                val libId = if (pendingFolderCreateNew) {
                    val folderName = BookImporter.queryTreeFolderName(this, treeUri)
                    val created = app.db.createLibrary(folderName, treeUri.toString())
                    app.prefs.activeLibraryId = created
                    created
                } else {
                    val target = pendingFolderTargetLibId ?: app.prefs.activeLibraryId
                    app.db.setLibraryFolderUri(target, treeUri.toString())
                    target
                }
                activeTab = NavTab.LIBRARY
                runFolderScan(treeUri, libId)
            }
        }
    }

    private fun rescanLibraryFolder(lib: Library) {
        val uriStr = lib.folderUri ?: return
        runFolderScan(Uri.parse(uriStr), lib.id)
    }

    private fun runFolderScan(treeUri: Uri, libraryId: Long) {
        val filter = pendingImportFilter
        loadingLabel.text = "   Scanning folder…"
        loadingOverlay.visibility = View.VISIBLE
        app.ioExecutor.execute {
            val scan = BookImporter.scanFolderTree(this, treeUri, app.db, filter)
            mainHandler.post {
                loadingOverlay.visibility = View.GONE
                showImportSelectionDialog(scan, libraryId)
            }
        }
    }

    private fun handleIncomingIntent(intent: Intent) {
        if (intent.action == Intent.ACTION_VIEW && intent.data != null) {
            importUris(listOf(intent.data!!), openFirst = true)
        }
    }

    private fun importUris(uris: List<Uri>, openFirst: Boolean = false) {
        loadingLabel.text = if (uris.size > 1) "   Importing (0/${uris.size})…" else "   Importing book…"
        loadingOverlay.visibility = View.VISIBLE
        val libId = app.prefs.activeLibraryId
        app.ioExecutor.execute {
            val imported = BookImporter.importUrisBatch(
                context = this,
                uris = uris,
                db = app.db,
                coverCache = app.coverCache,
                lowRam = app.prefs.lowRamMode,
                libraryId = libId,
                preserveSingleForOpen = openFirst || uris.size == 1
            ) { done, total ->
                if (total > 1) {
                    mainHandler.post {
                        loadingLabel.text = "   Importing ($done/$total)…"
                    }
                }
            }
            mainHandler.post {
                loadingOverlay.visibility = View.GONE
                if (imported.isEmpty()) {
                    Toast.makeText(this, "Unsupported file format. Supported: EPUB, TXT, MD, FB2, PDF, CBZ", Toast.LENGTH_LONG).show()
                } else {
                    refreshCurrentTab()
                    if (openFirst || imported.size == 1) {
                        openBook(imported.first())
                    } else {
                        Toast.makeText(this, "Imported ${imported.size} books", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun openBook(book: Book) {
        app.db.recordHistory(book.id)
        startActivity(Intent(this, ReaderActivity::class.java).apply {
            putExtra(ReaderActivity.EXTRA_BOOK_ID, book.id)
        })
    }

    private fun deleteBookFile(storedPath: String): Boolean {
        return try {
            if (org.paperlight.ereader.data.BookSource.isContentUri(storedPath)) {
                val uri = Uri.parse(storedPath)
                android.provider.DocumentsContract.deleteDocument(contentResolver, uri)
            } else {
                val f = File(storedPath)
                val ok = !f.exists() || f.delete()
                if (ok) {
                    android.media.MediaScannerConnection.scanFile(this, arrayOf(f.absolutePath), null, null)
                }
                ok
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun startOfDayMillis(dayOffset: Int): Long {
        return Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, dayOffset)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    companion object {
        private const val REQ_PICK_BOOK = 1001
        private const val REQ_PICK_FOLDER = 1002
        private const val REQ_PERM_STORAGE = 1003
        private const val REQ_ALL_FILES_ACCESS = 1004
    }
}
