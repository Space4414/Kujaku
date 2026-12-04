@file:OptIn(org.koitharu.kotatsu.parsers.DirectParsersAccess::class)

package ani.dantotsu.home

import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.text.InputType
import android.widget.EditText
import android.widget.ScrollView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.bumptech.glide.Glide
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import ani.dantotsu.R
import ani.dantotsu.databinding.ItemMediaCompactBinding
import ani.dantotsu.loadImage
import ani.dantotsu.media.Media
import ani.dantotsu.media.Author
import ani.dantotsu.media.MediaDetailsActivity
import ani.dantotsu.media.Selected
import ani.dantotsu.media.manga.Manga
import ani.dantotsu.parsers.HMangaSources
import ani.dantotsu.parsers.KotatsuMangaParser
import ani.dantotsu.parsers.KotatsuVerificationCancelled
import ani.dantotsu.parsers.MangaSources
import ani.dantotsu.parsers.ShowResponse
import ani.dantotsu.parsers.kotatsu.KotatsuSources
import ani.dantotsu.settings.saving.PrefManager
import ani.dantotsu.settings.saving.PrefName
import eu.kanade.tachiyomi.source.model.SManga
import ani.dantotsu.themes.ThemeManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.koitharu.kotatsu.parsers.InternalParsersApi
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaListFilterOptions
import org.koitharu.kotatsu.parsers.model.MangaState
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.parsers.model.SortOrder

/** Browse, search and filter one enabled Kotatsu source. */
@OptIn(InternalParsersApi::class)
class ExploreSourceActivity : AppCompatActivity() {
    private lateinit var parser: KotatsuMangaParser
    private lateinit var resultsAdapter: ResultsAdapter
    private lateinit var searchInput: EditText
    private lateinit var progress: ProgressBar
    private lateinit var message: TextView
    private lateinit var sortButton: TextView
    private lateinit var filterButton: TextView
    private var sourceFaviconUrl: String? = null
    private lateinit var discoveryRoot: LinearLayout
    private lateinit var browseRoot: LinearLayout
    private lateinit var sourcePageAdapter: KotatsuMangaPageAdapter

    private var filterOptions = MangaListFilterOptions()
    private var selectedSort: SortOrder = SortOrder.UPDATED
    private val includedTags = linkedSetOf<MangaTag>()
    private val excludedTags = linkedSetOf<MangaTag>()
    private val selectedStates = linkedSetOf<MangaState>()
    private var activeQuery = ""
    private var pendingOpenLink: String? = null
    private var pageOffset = 0
    private var loading = false
    private var openingManga = false
    private var canLoadMore = true
    private var refreshingSourceHome = false
    private var filterOptionsLoaded = false
    private var faviconLoading = false
    private val sourceCacheKey: String get() = "kotatsu_discovery_" + intent.getStringExtra(EXTRA_SOURCE_NAME).orEmpty()
    private val results = mutableListOf<ShowResponse>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeManager(this).applyTheme()
        val sourceName = intent.getStringExtra(EXTRA_SOURCE_NAME) ?: run { finish(); return }
        val source = KotatsuSources.source(sourceName) ?: run { finish(); return }
        parser = KotatsuMangaParser(source)
        // Reuse the favicon fetched safely on the Explore grid. A favicon is optional
        // decoration and must not be able to launch a Cloudflare challenge by itself.
        sourceFaviconUrl = PrefManager.getCustomVal("kotatsu_source_favicon_$sourceName", "")
            .takeIf { it.isNotBlank() }
        activeQuery = intent.getStringExtra(EXTRA_QUERY).orEmpty()
        pendingOpenLink = intent.getStringExtra(EXTRA_OPEN_LINK)
        selectedSort = SortOrder.UPDATED

        browseRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(12))
            setBackgroundColor(color(com.google.android.material.R.attr.colorSurface))
        }
        val toolbar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        toolbar.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_round_arrow_back_ios_new_24)
            imageTintList = android.content.res.ColorStateList.valueOf(color(com.google.android.material.R.attr.colorOnBackground))
            contentDescription = getString(R.string.navigate_back)
            setPadding(dp(8), dp(8), dp(16), dp(8))
            setOnClickListener {
                if (PrefManager.getVal(PrefName.KotatsuDiscoveryLayout)) showDiscoveryScreen() else finish()
            }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        toolbar.addView(TextView(this).apply {
            text = source.title; textSize = 21f; setTypeface(typeface, Typeface.BOLD)
            setTextColor(color(com.google.android.material.R.attr.colorOnBackground))
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        browseRoot.addView(toolbar)
        browseRoot.addView(TextView(this).apply {
            text = getString(R.string.explore_source_hint, source.locale.ifBlank { "Multi-language" })
            textSize = 13f; setTextColor(color(com.google.android.material.R.attr.colorOnSurface))
            setPadding(0, dp(2), 0, dp(14))
        })
        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = rounded(color(com.google.android.material.R.attr.colorSurface), dp(22))
            setPadding(dp(16), 0, dp(12), 0)
        }
        searchInput = EditText(this).apply {
            hint = getString(R.string.explore_search_hint, source.title)
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setTextColor(color(com.google.android.material.R.attr.colorOnSurface))
            setHintTextColor(color(com.google.android.material.R.attr.colorOnSurface))
            setBackgroundColor(android.graphics.Color.TRANSPARENT); textSize = 15f
            layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f)
            setOnEditorActionListener { _, actionId, event ->
                val submitSearch = actionId == EditorInfo.IME_ACTION_SEARCH ||
                    (event?.keyCode == KeyEvent.KEYCODE_ENTER &&
                        event.action == KeyEvent.ACTION_DOWN)
                if (submitSearch) {
                    activeQuery = searchInput.text.toString().trim()
                    loadPage(reset = true)
                    true
                } else false
            }
        }
        searchInput.setText(activeQuery)
        searchRow.addView(searchInput)
        searchRow.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_round_search_24)
            imageTintList = android.content.res.ColorStateList.valueOf(color(com.google.android.material.R.attr.colorPrimary))
            contentDescription = getString(R.string.search); setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnClickListener { activeQuery = searchInput.text.toString().trim(); loadPage(reset = true) }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        browseRoot.addView(searchRow)
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(4))
        }
        sortButton = actionText("↕  " + sortLabel(selectedSort)).apply {
            setOnClickListener { showSortDialog() }
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(6) }
        }
        filterButton = actionText("☷  Filters").apply {
            setOnClickListener { showFilterDialog() }
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginStart = dp(6) }
        }
        actions.addView(sortButton); actions.addView(filterButton); browseRoot.addView(actions)
        val content = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val list = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@ExploreSourceActivity, 3)
            overScrollMode = RecyclerView.OVER_SCROLL_NEVER
            setPadding(0, dp(8), 0, dp(90)); clipToPadding = false
        }
        resultsAdapter = ResultsAdapter { openManga(it) }
        list.adapter = resultsAdapter
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val manager = recyclerView.layoutManager as? GridLayoutManager ?: return
                if (dy > 0 && canLoadMore && !loading &&
                    manager.findLastVisibleItemPosition() >= resultsAdapter.itemCount - 5
                ) loadPage(reset = false)
            }
        })
        content.addView(list)
        progress = ProgressBar(this).apply { visibility = android.view.View.GONE }
        content.addView(progress, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER))
        message = TextView(this).apply {
            text = getString(R.string.explore_search_prompt); textSize = 14f; gravity = Gravity.CENTER
            setTextColor(color(com.google.android.material.R.attr.colorOnSurface))
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        content.addView(message, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        browseRoot.addView(content)

        discoveryRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(color(com.google.android.material.R.attr.colorSurface))
        }
        val discoveryToolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(8))
        }
        discoveryToolbar.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_round_arrow_back_ios_new_24)
            imageTintList = android.content.res.ColorStateList.valueOf(color(com.google.android.material.R.attr.colorOnBackground))
            contentDescription = getString(R.string.navigate_back); setPadding(dp(8), dp(8), dp(16), dp(8))
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        discoveryToolbar.addView(TextView(this).apply {
            text = source.title; textSize = 20f; setTypeface(typeface, Typeface.BOLD)
            setTextColor(color(com.google.android.material.R.attr.colorOnBackground))
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        discoveryToolbar.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_round_refresh_24)
            imageTintList = android.content.res.ColorStateList.valueOf(color(com.google.android.material.R.attr.colorPrimary))
            contentDescription = "Refresh source feed"
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setOnClickListener {
                lifecycleScope.launch { loadSourceHome(forceRefresh = true) }
            }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        discoveryToolbar.addView(TextView(this).apply {
            text = getString(R.string.explore_browse_all); textSize = 13f
            setTypeface(typeface, Typeface.BOLD); setTextColor(color(com.google.android.material.R.attr.colorPrimary))
            setPadding(dp(12), dp(10), dp(4), dp(10)); setOnClickListener { showBrowseScreen() }
        })
        discoveryRoot.addView(discoveryToolbar)
        val discoveryList = RecyclerView(this).apply {
            layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this@ExploreSourceActivity)
            overScrollMode = RecyclerView.OVER_SCROLL_NEVER; clipToPadding = false
            setPadding(0, 0, 0, dp(24))
        }
        sourcePageAdapter = KotatsuMangaPageAdapter(
            activity = this, parser = parser, sourceKey = sourceName, faviconUrl = sourceFaviconUrl,
            onSearch = { showBrowseScreen(); searchInput.requestFocus() },
            onSort = { order -> selectedSort = order; refreshSortLabel(); showBrowseScreen() },
            onFilters = { showBrowseScreen(); showFilterDialog() },
            onSourcePicker = { showSourcePicker() },
        )
        discoveryList.adapter = sourcePageAdapter
        discoveryRoot.addView(discoveryList, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        val searchField = discoveryRoot.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.searchBar)
        val themeBackground = color(android.R.attr.windowBackground)
        searchField?.boxBackgroundColor = (themeBackground and 0x00FFFFFF) or 0x28000000

        val screens = FrameLayout(this)
        screens.addView(discoveryRoot, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        screens.addView(browseRoot, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        val useDiscoveryLayout: Boolean = PrefManager.getVal(PrefName.KotatsuDiscoveryLayout)
        discoveryRoot.isVisible = useDiscoveryLayout
        browseRoot.isVisible = !useDiscoveryLayout
        setContentView(screens)
        lifecycleScope.launch {
            val availableSorts = withContext(Dispatchers.IO) { parser.availableSortOrders }
            selectedSort = availableSorts.firstOrNull { it == SortOrder.UPDATED } ?: availableSorts.firstOrNull() ?: SortOrder.UPDATED
            if (useDiscoveryLayout) {
                // Render cached discovery data before doing optional source-icon network work.
                loadSourceHome()
                if (activeQuery.isNotBlank() || pendingOpenLink != null) showBrowseScreen()
                sourcePageAdapter.setFavicon(sourceFaviconUrl)
            } else {
                // The classic catalogue does not need a favicon or discovery feed.
                // Start its first page immediately instead of waiting for an unrelated request.
                refreshSortLabel()
                if (activeQuery.isNotBlank() || pendingOpenLink != null) {
                    showBrowseScreen()
                } else {
                    loadPage(reset = true)
                }
            }
        }
    }

    private fun loadSourceFavicon() {
        // Do not retry favicon discovery here. The Explore grid performs this optional
        // request without browser verification and persists successful results.
        if (sourceFaviconUrl != null) resultsAdapter.setSourceFavicon(sourceFaviconUrl)
    }

    private fun showSourcePicker() {
        val enabled = KotatsuSources.enabledNames().mapNotNull { KotatsuSources.source(it) }
        if (enabled.isEmpty()) return
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.kotatsu_sources)
            .setView(ScrollView(this).apply { addView(content) })
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        enabled.forEach { source ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                isClickable = true
                isFocusable = true
            }
            val icon = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(14) }
                setImageResource(R.drawable.ic_round_book_24)
                scaleType = ImageView.ScaleType.FIT_CENTER
                tag = source.name
            }
            val title = TextView(this).apply {
                text = source.title
                textSize = 15f
                setTextColor(color(com.google.android.material.R.attr.colorOnSurface))
                maxLines = 1
            }
            row.addView(icon)
            row.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.setOnClickListener {
                dialog.dismiss()
                startActivity(Intent(this, ExploreSourceActivity::class.java).putExtra(EXTRA_SOURCE_NAME, source.name))
                finish()
            }
            content.addView(row)
        }
        dialog.show()
    }

    private fun showDiscoveryScreen() {
        if (!PrefManager.getVal(PrefName.KotatsuDiscoveryLayout, true)) {
            finish()
            return
        }
        discoveryRoot.isVisible = true
        browseRoot.isVisible = false
    }

    @Deprecated("Deprecated in Android")
    override fun onBackPressed() {
        if (::browseRoot.isInitialized && browseRoot.isVisible &&
            PrefManager.getVal(PrefName.KotatsuDiscoveryLayout)
        ) {
            showDiscoveryScreen()
        } else {
            finish()
        }
    }

    private fun showBrowseScreen() {
        discoveryRoot.isVisible = false
        browseRoot.isVisible = true
        loadPage(reset = true)
    }

    private suspend fun loadSourceHome(forceRefresh: Boolean = false) {
        if (refreshingSourceHome) return
        refreshingSourceHome = true
        try {
            // Rebuild Kujaku's shared source registry off the UI thread before
            // mapping cached/source results into native Media cards.
            withContext(Dispatchers.IO) { MangaSources.refreshKotatsuSources() }
            val available = withContext(Dispatchers.IO) { parser.availableSortOrders }
            val popular = available.firstOrNull { it == SortOrder.POPULARITY_WEEK || it == SortOrder.POPULARITY }
            val latest = SortOrder.UPDATED.takeIf { it in available }
            val added = available.firstOrNull { it == SortOrder.ADDED || it == SortOrder.NEWEST }
            val rated = SortOrder.RATING.takeIf { it in available }
            val featured = popular ?: latest ?: available.firstOrNull()
            val sorts = listOfNotNull(featured, popular, latest, added, rated).distinct()
            if (sorts.isEmpty()) return

            val cachedPages = withContext(Dispatchers.IO) {
                sorts.associateWith { sort -> KotatsuMangaPageAdapter.readCached(sourceCacheKey, sort) }
            }
            val hasCachedFeed = cachedPages.values.any { it.isNotEmpty() }
            if (hasCachedFeed) {
                sourcePageAdapter.submit(
                    featuredItems = featured?.let { cachedPages[it].orEmpty() }.orEmpty(),
                    popularItems = popular?.let { cachedPages[it].orEmpty() }.orEmpty(),
                    latestItems = latest?.let { cachedPages[it].orEmpty() }.orEmpty(),
                    recentlyAddedItems = added?.let { cachedPages[it].orEmpty() }.orEmpty(),
                    highestRatedItems = rated?.let { cachedPages[it].orEmpty() }.orEmpty(),
                )
            }

            val lastRefresh = PrefManager.getCustomVal(sourceCacheKey + "_refreshed_at", 0L)
            val cacheIsFresh = System.currentTimeMillis() - lastRefresh < KotatsuMangaPageAdapter.CACHE_TTL
            if (!forceRefresh && hasCachedFeed && cacheIsFresh) {
                // Paint the cached feed immediately, but still perform one lightweight
                // catalogue request after the user opens this source. This is what lets
                // sources that require Cloudflare show verification on source entry,
                // rather than during Explore's background favicon loading.
                val probeSort = featured ?: sorts.first()
                val freshFeatured = withContext(Dispatchers.IO) {
                    parser.getList(0, probeSort, MangaListFilter.EMPTY)
                }
                if (freshFeatured.isNotEmpty()) {
                    withContext(Dispatchers.IO) {
                        KotatsuMangaPageAdapter.writeCached(sourceCacheKey, probeSort, freshFeatured)
                        PrefManager.setCustomVal(sourceCacheKey + "_refreshed_at", System.currentTimeMillis())
                    }
                    val refreshed = cachedPages.toMutableMap().apply { put(probeSort, freshFeatured) }
                    sourcePageAdapter.submit(
                        featuredItems = featured?.let { refreshed[it].orEmpty() }.orEmpty(),
                        popularItems = popular?.let { refreshed[it].orEmpty() }.orEmpty(),
                        latestItems = latest?.let { refreshed[it].orEmpty() }.orEmpty(),
                        recentlyAddedItems = added?.let { refreshed[it].orEmpty() }.orEmpty(),
                        highestRatedItems = rated?.let { refreshed[it].orEmpty() }.orEmpty(),
                    )
                }
                return
            }

            val freshPages = withContext(Dispatchers.IO) {
                val loaded = linkedMapOf<SortOrder, List<ShowResponse>>()
                sorts.forEach { sort ->
                    val page = try {
                        parser.getList(0, sort, MangaListFilter.EMPTY)
                    } catch (cancelled: KotatsuVerificationCancelled) {
                        throw cancelled
                    } catch (error: Exception) {
                        ani.dantotsu.util.Logger.log(error)
                        emptyList()
                    }
                    if (page.isNotEmpty() || cachedPages[sort].isNullOrEmpty()) loaded[sort] = page
                }
                loaded
            }
            withContext(Dispatchers.IO) {
                freshPages.forEach { (sort, items) ->
                    KotatsuMangaPageAdapter.writeCached(sourceCacheKey, sort, items)
                }
                if (freshPages.values.any { it.isNotEmpty() }) {
                    PrefManager.setCustomVal(sourceCacheKey + "_refreshed_at", System.currentTimeMillis())
                }
            }
            val merged = cachedPages.toMutableMap().apply { putAll(freshPages) }
            sourcePageAdapter.submit(
                featuredItems = featured?.let { merged[it].orEmpty() }.orEmpty(),
                popularItems = popular?.let { merged[it].orEmpty() }.orEmpty(),
                latestItems = latest?.let { merged[it].orEmpty() }.orEmpty(),
                recentlyAddedItems = added?.let { merged[it].orEmpty() }.orEmpty(),
                highestRatedItems = rated?.let { merged[it].orEmpty() }.orEmpty(),
            )
        } catch (_: KotatsuVerificationCancelled) {
            // Back from verification cancels this source visit. Close this screen so
            // the user returns directly to the Explore tab instead of an empty catalogue.
            finish()
        } finally {
            refreshingSourceHome = false
        }
    }

    private fun loadFilterOptions() {
        if (filterOptionsLoaded) return
        filterOptionsLoaded = true
        lifecycleScope.launch {
            runCatching { withContext(Dispatchers.IO) { parser.getFilterOptions() } }
                .onSuccess { filterOptions = it; refreshFilterLabel() }
        }
    }

    private fun loadPage(reset: Boolean) {
        if (loading || (!reset && !canLoadMore)) return
        if (reset) {
            pageOffset = 0
            canLoadMore = true
            results.clear()
            resultsAdapter.submit(emptyList())
            message.isVisible = false
        }
        loading = true
        progress.isVisible = true
        lifecycleScope.launch {
            val filter = MangaListFilter(
                query = activeQuery.takeIf { it.isNotBlank() },
                tags = includedTags.toSet(),
                tagsExclude = excludedTags.toSet(),
                states = selectedStates.toSet(),
            )
            val requestedOffset = pageOffset
            val requestedSort = selectedSort
            val page = runCatching {
                withContext(Dispatchers.IO) { parser.getList(requestedOffset, requestedSort, filter) }
            }.getOrElse {
                if (it is KotatsuVerificationCancelled) {
                    finish()
                    return@launch
                }
                ani.dantotsu.util.Logger.log(it)
                emptyList()
            }
            loading = false
            progress.isVisible = false
            if (!filterOptionsLoaded) loadFilterOptions()
            if (sourceFaviconUrl == null) loadSourceFavicon()
            if (page.isEmpty()) {
                canLoadMore = false
                if (results.isEmpty()) {
                    message.text = getString(R.string.explore_no_results)
                    message.isVisible = true
                }
                return@launch
            }
            pageOffset += page.size
            results.addAll(page)
            resultsAdapter.submit(results)
            message.isVisible = false
            canLoadMore = page.isNotEmpty()
            pendingOpenLink?.let { target ->
                results.firstOrNull { it.link == target }?.let { match ->
                    pendingOpenLink = null
                    openManga(match)
                    return@launch
                }
            }
        }
    }

    private fun showSortDialog() {
        val orders = parser.availableSortOrders.sortedBy { sortLabel(it) }
        val labels = orders.map { sortLabel(it) }.toTypedArray()
        val selected = orders.indexOf(selectedSort).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("Sort manga")
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                selectedSort = orders[which]
                refreshSortLabel()
                dialog.dismiss()
                loadPage(reset = true)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showFilterDialog() {
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (filterOptions.availableTags.isNotEmpty()) {
            actions += "Include genres" to { showTagDialog(exclude = false) }
            if (parser.filterCapabilities.isTagsExclusionSupported) {
                actions += "Exclude genres" to { showTagDialog(exclude = true) }
            }
        }
        if (filterOptions.availableStates.isNotEmpty()) {
            actions += "Publication status" to { showStateDialog() }
        }
        if (includedTags.isNotEmpty() || excludedTags.isNotEmpty() || selectedStates.isNotEmpty()) {
            actions += "Clear filters" to {
                includedTags.clear()
                excludedTags.clear()
                selectedStates.clear()
                refreshFilterLabel()
                loadPage(reset = true)
            }
        }
        if (actions.isEmpty()) {
            showNoFiltersMessage()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Filter manga")
            .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                actions[which].second.invoke()
            }
            .show()
    }

    private fun showTagDialog(exclude: Boolean) {
        val tags = filterOptions.availableTags.sortedBy { it.title.lowercase() }
        if (tags.isEmpty()) {
            showNoFiltersMessage()
            return
        }
        val selected = (if (exclude) excludedTags else includedTags).toMutableSet()
        val checked = BooleanArray(tags.size) { tags[it] in selected }
        AlertDialog.Builder(this)
            .setTitle(if (exclude) "Exclude genres" else "Include genres")
            .setMultiChoiceItems(tags.map { it.title }.toTypedArray(), checked) { _, which, isChecked ->
                if (isChecked) selected.add(tags[which]) else selected.remove(tags[which])
            }
            .setNeutralButton("Clear") { _, _ ->
                if (exclude) excludedTags.clear() else includedTags.clear()
                refreshFilterLabel()
                loadPage(reset = true)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("Apply") { _, _ ->
                if (exclude) {
                    excludedTags.clear()
                    excludedTags.addAll(selected)
                } else {
                    includedTags.clear()
                    includedTags.addAll(selected)
                }
                refreshFilterLabel()
                loadPage(reset = true)
            }
            .show()
    }

    private fun showStateDialog() {
        val states = filterOptions.availableStates.sortedBy { it.name }
        if (states.isEmpty()) {
            showNoFiltersMessage()
            return
        }
        val selected = selectedStates.toMutableSet()
        val checked = BooleanArray(states.size) { states[it] in selected }
        AlertDialog.Builder(this)
            .setTitle("Publication status")
            .setMultiChoiceItems(states.map { stateLabel(it) }.toTypedArray(), checked) { _, which, isChecked ->
                if (isChecked) selected.add(states[which]) else selected.remove(states[which])
            }
            .setNeutralButton("Clear") { _, _ ->
                selectedStates.clear()
                refreshFilterLabel()
                loadPage(reset = true)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("Apply") { _, _ ->
                selectedStates.clear()
                selectedStates.addAll(selected)
                refreshFilterLabel()
                loadPage(reset = true)
            }
            .show()
    }

    private fun showNoFiltersMessage() {
        AlertDialog.Builder(this)
            .setMessage("This source does not provide filter options.")
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun refreshSortLabel() {
        sortButton.text = "↕  " + sortLabel(selectedSort)
    }

    private fun refreshFilterLabel() {
        val count = includedTags.size + excludedTags.size + selectedStates.size
        filterButton.text = if (count == 0) "☷  Filters" else "☷  Filters ($count)"
    }

    private fun sortLabel(order: SortOrder): String = when (order) {
        SortOrder.UPDATED -> "Recently updated"
        SortOrder.UPDATED_ASC -> "Oldest updated"
        SortOrder.POPULARITY -> "Most popular"
        SortOrder.POPULARITY_ASC -> "Least popular"
        SortOrder.RATING -> "Highest rated"
        SortOrder.RATING_ASC -> "Lowest rated"
        SortOrder.NEWEST -> "Newest"
        SortOrder.NEWEST_ASC -> "Oldest"
        SortOrder.ALPHABETICAL -> "A to Z"
        SortOrder.ALPHABETICAL_DESC -> "Z to A"
        SortOrder.ADDED -> "Recently added"
        SortOrder.ADDED_ASC -> "Oldest added"
        SortOrder.RELEVANCE -> "Relevance"
        SortOrder.POPULARITY_HOUR -> "Popular this hour"
        SortOrder.POPULARITY_TODAY -> "Popular today"
        SortOrder.POPULARITY_WEEK -> "Popular this week"
        SortOrder.POPULARITY_MONTH -> "Popular this month"
        SortOrder.POPULARITY_YEAR -> "Popular this year"
    }

    private fun stateLabel(state: MangaState): String = when (state) {
        MangaState.ONGOING -> "Ongoing"
        MangaState.FINISHED -> "Completed"
        MangaState.ABANDONED -> "Cancelled"
        MangaState.PAUSED -> "On hiatus"
        MangaState.UPCOMING -> "Upcoming"
        MangaState.RESTRICTED -> "Restricted"
    }

    private fun actionText(label: String) = TextView(this).apply {
        text = label
        textSize = 14f
        gravity = Gravity.CENTER
        maxLines = 1
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(color(com.google.android.material.R.attr.colorPrimary))
        background = rounded(color(com.google.android.material.R.attr.colorSurface), dp(16))
        setPadding(dp(10), 0, dp(10), 0)
    }

    private fun openManga(result: ShowResponse) {
        if (openingManga) return
        val sources = if (parser.isNSFW) HMangaSources else MangaSources
        val sourceIndex = sources.names.indexOf(parser.displayName)
        if (sourceIndex < 0) {
            message.text = getString(R.string.explore_source_unavailable)
            message.isVisible = true
            return
        }
        openingManga = true
        progress.isVisible = true
        lifecycleScope.launch {
            val metadata = runCatching {
                withContext(Dispatchers.IO) {
                    MangaSources.refreshKotatsuSources()
                    parser.getMetadata(result.link, result.extra, result.sManga)
                }
            }.onFailure { ani.dantotsu.util.Logger.log(it) }.getOrNull()
            progress.isVisible = false
            openingManga = false
            if (isFinishing || isDestroyed) return@launch

            val hash = (intent.getStringExtra(EXTRA_SOURCE_NAME) + ":" + result.link).hashCode().toLong()
            val mediaId = (-(kotlin.math.abs(hash) % (Int.MAX_VALUE - 1))).toInt().coerceAtMost(-2)
            val fallbackAuthors = listOfNotNull(result.sManga?.author, result.sManga?.artist)
                .flatMap { it.split(",") }.map { it.trim() }.filter { it.isNotEmpty() }
            val authors = metadata?.authors?.takeIf { it.isNotEmpty() } ?: fallbackAuthors
            val genres = metadata?.genres?.takeIf { it.isNotEmpty() }
                ?: result.sManga?.genre?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            val media = Media(
                manga = Manga(
                    totalChapters = metadata?.chapterCount,
                    author = authors.takeIf { it.isNotEmpty() }?.joinToString(", ")
                        ?.let { Author(id = 0, name = it, image = null, role = "Author") },
                ),
                id = mediaId,
                name = result.name,
                nameRomaji = result.name,
                userPreferredName = result.name,
                cover = result.sManga?.thumbnail_url,
                isAdult = parser.isNSFW,
                format = "MANGA",
                source = parser.name,
                status = metadata?.status,
                meanScore = metadata?.rating?.let { (it * 100).toInt() },
                tags = ArrayList(genres.distinct()),
                synonyms = ArrayList(metadata?.alternativeTitles.orEmpty()),
                description = metadata?.description ?: result.sManga?.description,
            )
            val selected = Selected(window = 0, sourceIndex = sourceIndex)
            media.selected = selected
            PrefManager.setCustomVal("Selected-$mediaId", selected)
            sources.saveResponse(sourceIndex, mediaId, result)
            val sourceKey = intent.getStringExtra(EXTRA_SOURCE_NAME).orEmpty()
            val favicon = sourceFaviconUrl ?: withContext(Dispatchers.IO) {
                runCatching { parser.getFaviconUrl() }.getOrNull()
            }
            KotatsuContinueReading.remember(
                this@ExploreSourceActivity,
                KotatsuContinueEntry(
                    mediaId = mediaId,
                    sourceKey = sourceKey,
                    parserName = parser.name,
                    sourceTitle = parser.displayName,
                    title = result.name,
                    cover = result.sManga?.thumbnail_url,
                    description = metadata?.description ?: result.sManga?.description,
                    genres = genres.distinct(),
                    alternativeTitles = metadata?.alternativeTitles.orEmpty(),
                    author = authors.joinToString(", ").takeIf { it.isNotBlank() },
                    status = metadata?.status,
                    rating = metadata?.rating?.let { (it * 100).toInt() },
                    chapterCount = metadata?.chapterCount,
                    sourceIcon = favicon,
                    isAdult = parser.isNSFW,
                ),
            )
            startActivity(
                Intent(this@ExploreSourceActivity, MediaDetailsActivity::class.java)
                    .putExtra("media", media)
                    .putExtra(MediaDetailsActivity.EXTRA_EXPLORE_SOURCE, parser.name)
                    .putExtra(MediaDetailsActivity.EXTRA_EXPLORE_SOURCE_INDEX, sourceIndex),
            )
        }
    }

    private inner class ResultsAdapter(
        private val onClick: (ShowResponse) -> Unit,
    ) : RecyclerView.Adapter<ResultsAdapter.Holder>() {
        private val items = mutableListOf<ShowResponse>()
        private val chapterCounts = mutableMapOf<String, Int>()
        private val chapterCountRequests = mutableSetOf<String>()
        private val chapterCountSemaphore = Semaphore(2)
        private var faviconUrl: String? = null

        fun setSourceFavicon(url: String?) {
            faviconUrl = url
            notifyItemRangeChanged(0, items.size)
        }

        fun submit(items: List<ShowResponse>) {
            this.items.clear()
            this.items.addAll(items)
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): Holder {
            val binding = ItemMediaCompactBinding.inflate(
                android.view.LayoutInflater.from(parent.context),
                parent,
                false,
            )
            val sourceBadge = ImageView(parent.context).apply {
                layoutParams = FrameLayout.LayoutParams(dp(26), dp(26), Gravity.TOP or Gravity.START).apply {
                    setMargins(dp(6), dp(6), 0, 0)
                }
                background = rounded(color(com.google.android.material.R.attr.colorSurface), dp(9))
                setPadding(dp(4), dp(4), dp(4), dp(4))
                scaleType = ImageView.ScaleType.FIT_CENTER
                elevation = dp(10).toFloat()
                contentDescription = getString(R.string.explore_source_badge_description)
                visibility = android.view.View.GONE
            }
            binding.itemCompactCard.addView(sourceBadge)
            if (parser.isNSFW) {
                val adultBadge = TextView(this@ExploreSourceActivity).apply {
                    text = "18+"
                    textSize = 10f
                    setTypeface(typeface, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setTextColor(android.graphics.Color.WHITE)
                    background = rounded(color(com.google.android.material.R.attr.colorError), dp(9))
                    contentDescription = "18+ adult content"
                    elevation = dp(10).toFloat()
                }
                binding.itemCompactCard.addView(
                    adultBadge,
                    FrameLayout.LayoutParams(dp(34), dp(24), Gravity.TOP or Gravity.END).apply {
                        setMargins(0, dp(6), dp(6), 0)
                    },
                )
            }
            return Holder(binding, sourceBadge)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            val binding = holder.binding
            binding.itemCompactImage.loadImage(item.sManga?.thumbnail_url)
            binding.itemCompactTitle.text = item.name
            val rating = item.extra?.get("kotatsu.rating")?.toFloatOrNull()?.takeIf { it > 0f && it <= 1f }
            binding.itemCompactScoreBG.isVisible = rating != null
            if (rating != null) binding.itemCompactScore.text = String.format(java.util.Locale.getDefault(), "%.1f", rating * 10f)
            binding.itemCompactOngoing.isVisible = item.sManga?.status == SManga.ONGOING
            binding.itemCompactType.isVisible = false
            binding.itemCompactUserProgress.text = "~"
            val knownChapterCount = item.total ?: chapterCounts[item.link]
            binding.itemCompactTotal.text = " | ${knownChapterCount ?: "~"}"
            binding.itemCompactProgressContainer.isVisible = true
            if (holder.boundLink != item.link) {
                holder.metadataJob?.cancel()
                holder.boundLink = item.link
            }
            if (knownChapterCount == null && chapterCountRequests.add(item.link)) {
                holder.metadataJob = lifecycleScope.launch {
                    val count = try {
                        chapterCountSemaphore.withPermit {
                            withContext(Dispatchers.IO) {
                                parser.getMetadata(item.link, item.extra, item.sManga).chapterCount
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        ani.dantotsu.util.Logger.log(error)
                        null
                    }
                    if (count != null) {
                        chapterCounts[item.link] = count
                        if (holder.boundLink == item.link && holder.bindingAdapterPosition != RecyclerView.NO_POSITION) {
                            holder.binding.itemCompactTotal.text = " | $count"
                        }
                    } else {
                        chapterCountRequests.remove(item.link)
                    }
                }
            }
            holder.sourceBadge.visibility = android.view.View.VISIBLE
            if (!faviconUrl.isNullOrBlank()) {
                Glide.with(holder.sourceBadge).load(faviconUrl).centerInside().into(holder.sourceBadge)
            } else {
                Glide.with(holder.sourceBadge).clear(holder.sourceBadge)
                holder.sourceBadge.setImageResource(R.drawable.ic_round_book_24)
                holder.sourceBadge.imageTintList = android.content.res.ColorStateList.valueOf(
                    color(com.google.android.material.R.attr.colorPrimary)
                )
            }
            binding.root.setOnClickListener { onClick(item) }
        }

        override fun onViewRecycled(holder: Holder) {
            holder.metadataJob?.cancel()
            holder.boundLink?.let { link -> if (link !in chapterCounts) chapterCountRequests.remove(link) }
            holder.boundLink = null
            Glide.with(holder.sourceBadge).clear(holder.sourceBadge)
            super.onViewRecycled(holder)
        }

        override fun getItemCount() = items.size

        inner class Holder(val binding: ItemMediaCompactBinding, val sourceBadge: ImageView) : RecyclerView.ViewHolder(binding.root) {
            var metadataJob: Job? = null
            var boundLink: String? = null
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        window.decorView.systemUiVisibility = if (PrefManager.getVal<Boolean>(PrefName.ImmersiveMode)) {
            android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                android.view.View.SYSTEM_UI_FLAG_FULLSCREEN or
                android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        } else {
            android.view.View.SYSTEM_UI_FLAG_VISIBLE
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun color(attribute: Int): Int {
        val value = TypedValue()
        theme.resolveAttribute(attribute, value, true)
        return if (value.resourceId != 0) ContextCompat.getColor(this, value.resourceId) else value.data
    }

    private fun rounded(value: Int, radius: Int) =
        GradientDrawable().apply { setColor(value); cornerRadius = radius.toFloat() }

    companion object {
        const val EXTRA_SOURCE_NAME = "explore_source_name"
        const val EXTRA_QUERY = "explore_source_query"
        const val EXTRA_OPEN_LINK = "explore_source_open_link"
    }
}
