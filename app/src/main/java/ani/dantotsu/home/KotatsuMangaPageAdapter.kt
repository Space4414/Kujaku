package ani.dantotsu.home

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.LayoutAnimationController
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import ani.dantotsu.MediaPageTransformer
import ani.dantotsu.R
import ani.dantotsu.connections.anilist.Anilist
import ani.dantotsu.databinding.ItemMangaPageBinding
import ani.dantotsu.databinding.LayoutTrendingBinding
import ani.dantotsu.getThemeColor
import ani.dantotsu.loadImage
import ani.dantotsu.setSlideIn
import ani.dantotsu.setSlideUp
import ani.dantotsu.media.Author
import ani.dantotsu.media.Media
import ani.dantotsu.media.MediaAdaptor
import ani.dantotsu.media.Selected
import ani.dantotsu.media.manga.Manga
import ani.dantotsu.parsers.HMangaSources
import ani.dantotsu.parsers.KotatsuMangaParser
import ani.dantotsu.parsers.MangaSources
import ani.dantotsu.parsers.ShowResponse
import ani.dantotsu.settings.saving.PrefManager
import ani.dantotsu.settings.saving.PrefName
import eu.kanade.tachiyomi.source.model.SManga
import org.koitharu.kotatsu.parsers.model.SortOrder

/** Source-backed discovery page using Kujaku's native Manga tab components. */
class KotatsuMangaPageAdapter(
    private val activity: AppCompatActivity,
    private val parser: KotatsuMangaParser,
    private val sourceKey: String,
    private var faviconUrl: String?,
    private val onSearch: () -> Unit,
    private val onSort: (SortOrder) -> Unit,
    private val onFilters: () -> Unit,
    private val onSourcePicker: () -> Unit,
) : RecyclerView.Adapter<KotatsuMangaPageAdapter.PageHolder>() {
    companion object {
        const val CACHE_TTL = 30 * 60 * 1000L

        private fun cacheKey(sourceKey: String, sort: SortOrder) =
            "kotatsu_discovery_feed_${sourceKey}_${sort.name}"

        @Suppress("UNCHECKED_CAST")
        fun readCached(sourceKey: String, sort: SortOrder): List<ShowResponse> =
            runCatching {
                PrefManager.getNullableCustomVal(cacheKey(sourceKey, sort), null, ArrayList::class.java)
                    as? ArrayList<ShowResponse>
            }.getOrNull().orEmpty()

        fun writeCached(sourceKey: String, sort: SortOrder, items: List<ShowResponse>) {
            PrefManager.setCustomVal(cacheKey(sourceKey, sort), ArrayList(items))
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val performanceMode: Boolean
        get() = PrefManager.getVal(PrefName.KotatsuDiscoveryPerformanceMode)
    private var featured: List<Media> = emptyList()
    private val sections = linkedMapOf<String, List<Media>>()
    private var pageCallback: ViewPager2.OnPageChangeCallback? = null
    private var boundTrending: LayoutTrendingBinding? = null
    private var autoAdvance: Runnable? = null
    private var submitJob: Job? = null

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageHolder {
        return PageHolder(ItemMangaPageBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    }

    override fun onBindViewHolder(holder: PageHolder, position: Int) {
        val b = holder.binding
        val trending = LayoutTrendingBinding.bind(b.root)
        boundTrending = trending
        b.mangaListContainer.isVisible = false
        b.mangaPopular.isVisible = false
        b.mangaNovel.isVisible = false
        b.mangaNovelMore.isVisible = false
        b.mangaNovelRecyclerView.isVisible = false
        b.mangaNovelProgressBar.isVisible = false

        val background = activity.getThemeColor(android.R.attr.windowBackground)
        val transparentSurface = (background and 0x00FFFFFF) or 0x28000000
        trending.searchBar.boxBackgroundColor = transparentSurface
        (trending.userAvatar.parent as? com.google.android.material.card.MaterialCardView)?.setCardBackgroundColor(transparentSurface)
        trending.searchBar.hint = activity.getString(R.string.search)
        trending.searchBarText.setText(parser.displayName)
        trending.searchBarText.setOnClickListener { onSearch() }
        trending.searchBar.setEndIconOnClickListener { onSearch() }
        trending.userAvatar.contentDescription = parser.displayName
        if (!faviconUrl.isNullOrBlank()) {
            trending.userAvatar.loadImage(faviconUrl)
            trending.userAvatar.imageTintList = null
        } else {
            trending.userAvatar.setImageResource(R.drawable.ic_round_book_24)
            trending.userAvatar.imageTintList = android.content.res.ColorStateList.valueOf(
                activity.getThemeColor(com.google.android.material.R.attr.colorPrimary)
            )
        }
        trending.userAvatar.setOnClickListener { onSourcePicker() }
        trending.notificationCount.isVisible = false
        trending.trendingProgressBar.isVisible = featured.isEmpty()

        val banners = featured.toMutableList()
        if (banners.isNotEmpty()) {
            trending.trendingProgressBar.isVisible = false
            trending.trendingViewPager.adapter = MediaAdaptor(
                if (PrefManager.getVal(PrefName.SmallView)) 3 else 2,
                banners, activity, viewPager = trending.trendingViewPager,
                sourceIconUrl = faviconUrl, animateItems = !performanceMode && Build.VERSION.SDK_INT > Build.VERSION_CODES.N_MR1,
                kotatsuSourceKey = sourceKey,
            )
            trending.trendingViewPager.offscreenPageLimit = if (performanceMode || Build.VERSION.SDK_INT <= Build.VERSION_CODES.N_MR1) 1 else 3
            trending.trendingViewPager.getChildAt(0).overScrollMode = RecyclerView.OVER_SCROLL_NEVER
            // Match the Manga tab's page transition in both performance modes.
            trending.trendingViewPager.setPageTransformer(MediaPageTransformer())
            pageCallback?.let { trending.trendingViewPager.unregisterOnPageChangeCallback(it) }
            val scheduleAutoAdvance = {
                autoAdvance?.let(handler::removeCallbacks)
                if (PrefManager.getVal(PrefName.TrendingScroller) && banners.size > 1) {
                    autoAdvance = Runnable {
                        if (boundTrending === trending && trending.trendingViewPager.adapter != null) {
                            trending.trendingViewPager.currentItem =
                                (trending.trendingViewPager.currentItem + 1) % banners.size
                        }
                    }
                    autoAdvance?.let { handler.postDelayed(it, 4000L) }
                }
            }
            pageCallback = object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    super.onPageSelected(position)
                    scheduleAutoAdvance()
                }
            }
            trending.trendingViewPager.registerOnPageChangeCallback(pageCallback!!)
            // ViewPager2 may not dispatch the initial selection after a late callback registration.
            scheduleAutoAdvance()
        }

        section(b.mangaTrendingManga, b.mangaTrendingMangaMore, b.mangaTrendingMangaProgressBar, b.mangaTrendingMangaRecyclerView, "Popular")
        section(b.mangaTrendingManhwa, b.mangaTrendingManhwaMore, b.mangaTrendingManhwaProgressBar, b.mangaTrendingManhwaRecyclerView, "Latest updates")
        section(b.mangaTopRated, b.mangaTopRatedMore, b.mangaTopRatedProgressBar, b.mangaTopRatedRecyclerView, "Recently added")
        section(b.mangaMostFav, b.mangaMostFavMore, b.mangaMostFavProgressBar, b.mangaMostFavRecyclerView, "Highest rated")
    }

    private fun section(title: View, more: View, progress: View, recycler: RecyclerView, key: String) {
        val items = sections[key].orEmpty()
        val visible = items.isNotEmpty()
        title.isVisible = visible
        more.isVisible = visible
        progress.isVisible = false
        recycler.isVisible = visible
        if (!visible) return
        (title as? android.widget.TextView)?.text = key
        recycler.layoutManager = LinearLayoutManager(activity, LinearLayoutManager.HORIZONTAL, false)
        recycler.adapter = MediaAdaptor(0, items.toMutableList(), activity, sourceIconUrl = faviconUrl, animateItems = !performanceMode && PrefManager.getVal(PrefName.LayoutAnimations), kotatsuSourceKey = sourceKey)
        if (PrefManager.getVal(PrefName.LayoutAnimations) && !performanceMode) {
            recycler.layoutAnimation = LayoutAnimationController(setSlideIn(), 0.25f)
            title.startAnimation(setSlideUp())
        }
        more.setOnClickListener { onSort(sortFor(key)) }
    }

    private fun sortFor(key: String): SortOrder = when (key) {
        "Popular" -> parser.availableSortOrders.firstOrNull { it == SortOrder.POPULARITY_WEEK || it == SortOrder.POPULARITY } ?: parser.availableSortOrders.first()
        "Latest updates" -> SortOrder.UPDATED
        "Recently added" -> parser.availableSortOrders.firstOrNull { it == SortOrder.ADDED || it == SortOrder.NEWEST } ?: parser.availableSortOrders.first()
        else -> SortOrder.RATING
    }

    fun setFavicon(url: String?) {
        faviconUrl = url
        notifyItemChanged(0)
    }

    fun submit(featuredItems: List<ShowResponse>, popularItems: List<ShowResponse>, latestItems: List<ShowResponse>, recentlyAddedItems: List<ShowResponse>, highestRatedItems: List<ShowResponse>) {
        submitJob?.cancel()
        submitJob = activity.lifecycleScope.launch {
            // Mapping also persists each source result into Kujaku's parser registry.
            // Keep that work off the main thread so a large first catalogue load cannot
            // freeze the Explore screen on lower-memory devices.
            val mapped = withContext(Dispatchers.IO) {
                listOf(
                    toMedia(featuredItems),
                    toMedia(popularItems),
                    toMedia(latestItems),
                    toMedia(recentlyAddedItems),
                    toMedia(highestRatedItems),
                )
            }
            featured = mapped[0]
            sections.clear()
            sections["Popular"] = mapped[1]
            sections["Latest updates"] = mapped[2]
            sections["Recently added"] = mapped[3]
            sections["Highest rated"] = mapped[4]
            notifyItemChanged(0)
        }
    }

    private fun toMedia(items: List<ShowResponse>): List<Media> {
        val sources = if (parser.isNSFW) HMangaSources else MangaSources
        val sourceIndex = sources.names.indexOf(parser.displayName)
        if (sourceIndex < 0) return emptyList()
        return items.distinctBy { it.link }.map { result ->
            val hash = (sourceKey + ":" + result.link).hashCode().toLong()
            val mediaId = (-(kotlin.math.abs(hash % (Int.MAX_VALUE - 1))).toInt()).coerceAtMost(-2)
            val authors = listOfNotNull(result.sManga?.author, result.sManga?.artist)
                .flatMap { it.split(",") }.map { it.trim() }.filter { it.isNotEmpty() }
            val genres = result.sManga?.genre?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            val media = Media(
                manga = Manga(totalChapters = result.total), id = mediaId,
                name = result.name, nameRomaji = result.name, userPreferredName = result.name,
                cover = result.sManga?.thumbnail_url, isAdult = parser.isNSFW,
                status = if (result.sManga?.status == SManga.ONGOING) activity.getString(R.string.status_releasing) else null,
                meanScore = result.extra?.get("kotatsu.rating")?.toFloatOrNull()?.takeIf { it > 0f && it <= 1f }?.let { (it * 100).toInt() },
                format = "MANGA", source = parser.name, tags = ArrayList(genres),
                description = result.sManga?.description,
                staff = authors.map { Author(id = 0, name = it, image = null, role = "Author") }.toCollection(ArrayList()),
            )
            val selected = Selected(window = 0, sourceIndex = sourceIndex)
            media.selected = selected
            PrefManager.setCustomVal("Selected-$mediaId", selected)
            sources.saveResponse(sourceIndex, mediaId, result)
            media
        }
    }

    override fun getItemCount() = 1
    override fun onViewRecycled(holder: PageHolder) {
        autoAdvance?.let(handler::removeCallbacks)
        pageCallback?.let { boundTrending?.trendingViewPager?.unregisterOnPageChangeCallback(it) }
        pageCallback = null
        boundTrending = null
        super.onViewRecycled(holder)
    }
    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        submitJob?.cancel()
        autoAdvance?.let(handler::removeCallbacks)
        pageCallback = null
        boundTrending = null
        super.onDetachedFromRecyclerView(recyclerView)
    }
    inner class PageHolder(val binding: ItemMangaPageBinding) : RecyclerView.ViewHolder(binding.root)
}
