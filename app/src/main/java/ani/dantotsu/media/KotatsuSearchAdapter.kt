package ani.dantotsu.media

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import ani.dantotsu.R
import ani.dantotsu.databinding.ItemMediaCompactBinding
import ani.dantotsu.loadImage
import com.bumptech.glide.Glide
import eu.kanade.tachiyomi.source.model.SManga
import ani.dantotsu.parsers.ShowResponse
import ani.dantotsu.parsers.KotatsuMangaParser

/** One manga result discovered from an enabled Kotatsu source. */
data class KotatsuSearchResult(
    val sourceName: String,
    val sourceTitle: String,
    val faviconUrl: String?,
    val response: ShowResponse,
    val parser: KotatsuMangaParser,
)

/** Native Kujaku card presentation for manga found outside AniList. */
class KotatsuSearchAdapter(
    private val activity: SearchActivity,
    private val onClick: (KotatsuSearchResult) -> Unit,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private val items = mutableListOf<KotatsuSearchResult>()
    private val chapterCounts = mutableMapOf<String, Int>()
    private val chapterCountRequests = mutableSetOf<String>()
    private val chapterCountSemaphore = Semaphore(2)

    fun submit(results: List<KotatsuSearchResult>) {
        val oldCount = items.size
        val newCount = results.size
        if (oldCount == 0 && newCount == 0) return
        items.clear()
        items.addAll(results)

        // This adapter sits below the editable global-search header. A full reset
        // invalidates the ConcatAdapter and can rebind that header mid-keystroke.
        // Dispatch row-level changes so the search field and cursor remain untouched.
        when {
            oldCount == 0 -> notifyItemRangeInserted(0, newCount + 1)
            newCount == 0 -> {
                notifyItemRangeRemoved(1, oldCount)
                notifyItemRemoved(0)
            }
            else -> {
                notifyItemRangeRemoved(1, oldCount)
                notifyItemRangeInserted(1, newCount)
            }
        }
    }

    fun clear() = submit(emptyList())

    override fun getItemCount(): Int = if (items.isEmpty()) 0 else items.size + 1
    override fun getItemViewType(position: Int): Int = if (position == 0) TYPE_HEADER else TYPE_MANGA

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val context = parent.context
        if (viewType == TYPE_HEADER) {
            val header = TextView(context).apply {
                text = context.getString(R.string.explore_other_sources)
                textSize = 18f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(resolveColor(context, com.google.android.material.R.attr.colorOnBackground))
                setPadding(dp(context, 4), dp(context, 16), dp(context, 4), dp(context, 8))
            }
            return HeaderHolder(header)
        }

        val binding = ItemMediaCompactBinding.inflate(
            android.view.LayoutInflater.from(context),
            parent,
            false,
        )
        val badge = ImageView(context).apply {
            layoutParams = FrameLayout.LayoutParams(dp(context, 26), dp(context, 26), Gravity.TOP or Gravity.START).apply {
                setMargins(dp(context, 6), dp(context, 6), 0, 0)
            }
            background = GradientDrawable().apply {
                setColor(resolveColor(context, com.google.android.material.R.attr.colorSurface))
                cornerRadius = dp(context, 9).toFloat()
            }
            setPadding(dp(context, 4), dp(context, 4), dp(context, 4), dp(context, 4))
            scaleType = ImageView.ScaleType.FIT_CENTER
            elevation = dp(context, 10).toFloat()
            contentDescription = context.getString(R.string.explore_source_badge_description)
        }
        binding.itemCompactCard.addView(badge)
        val adultBadge = TextView(context).apply {
            text = "18+"
            textSize = 10f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.WHITE)
            background = GradientDrawable().apply {
                setColor(resolveColor(context, com.google.android.material.R.attr.colorError))
                cornerRadius = dp(context, 8).toFloat()
            }
            layoutParams = FrameLayout.LayoutParams(dp(context, 34), dp(context, 24), Gravity.TOP or Gravity.END).apply {
                setMargins(0, dp(context, 6), dp(context, 6), 0)
            }
            elevation = dp(context, 10).toFloat()
            contentDescription = "18+ adult content"
        }
        binding.itemCompactCard.addView(adultBadge)
        return MangaHolder(binding, badge, adultBadge)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder is HeaderHolder) return
        holder as MangaHolder
        val item = items[position - 1]
        val binding = holder.binding
        val manga = item.response
        holder.adultBadge.visibility = if (item.parser.isNSFW) View.VISIBLE else View.GONE
        binding.itemCompactImage.loadImage(manga.sManga?.thumbnail_url)
        binding.itemCompactTitle.text = manga.name
        binding.itemCompactScoreBG.isVisible = false
        binding.itemCompactOngoing.isVisible = manga.sManga?.status == SManga.ONGOING
        binding.itemCompactType.isVisible = false
        binding.itemCompactUserProgress.text = "~"
        val knownChapterCount = manga.total ?: chapterCounts[manga.link]
        binding.itemCompactTotal.text = " | ${knownChapterCount ?: "~"}"
        binding.itemCompactProgressContainer.isVisible = true
        if (holder.boundLink != manga.link) {
            holder.metadataJob?.cancel()
            holder.boundLink = manga.link
        }
        if (knownChapterCount == null && chapterCountRequests.add(manga.link)) {
            holder.metadataJob = activity.lifecycleScope.launch {
                val count = try {
                    chapterCountSemaphore.withPermit {
                        item.parser.getMetadata(manga.link, manga.extra, manga.sManga).chapterCount
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (count != null) {
                    chapterCounts[manga.link] = count
                    if (holder.boundLink == manga.link && holder.bindingAdapterPosition != RecyclerView.NO_POSITION) {
                        holder.binding.itemCompactTotal.text = " | $count"
                    }
                } else {
                    chapterCountRequests.remove(manga.link)
                }
            }
        }

        Glide.with(holder.sourceBadge).clear(holder.sourceBadge)
        if (!item.faviconUrl.isNullOrBlank()) {
            holder.sourceBadge.setImageTintList(null)
            Glide.with(holder.sourceBadge).load(item.faviconUrl).centerInside().into(holder.sourceBadge)
        } else {
            holder.sourceBadge.setImageResource(R.drawable.ic_round_book_24)
            holder.sourceBadge.imageTintList = android.content.res.ColorStateList.valueOf(
                resolveColor(holder.sourceBadge.context, com.google.android.material.R.attr.colorPrimary),
            )
        }
        binding.root.setOnClickListener { onClick(item) }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is MangaHolder) {
            holder.metadataJob?.cancel()
            holder.boundLink?.let { link -> if (link !in chapterCounts) chapterCountRequests.remove(link) }
            holder.boundLink = null
            Glide.with(holder.sourceBadge).clear(holder.sourceBadge)
        }
        super.onViewRecycled(holder)
    }

    private class HeaderHolder(view: View) : RecyclerView.ViewHolder(view)
    private class MangaHolder(
        val binding: ItemMediaCompactBinding,
        val sourceBadge: ImageView,
        val adultBadge: TextView,
    ) : RecyclerView.ViewHolder(binding.root) {
        var metadataJob: Job? = null
        var boundLink: String? = null
    }

    private companion object {
        const val TYPE_HEADER = 0
        const val TYPE_MANGA = 1
        fun dp(context: android.content.Context, value: Int) =
            (value * context.resources.displayMetrics.density).toInt()
        fun resolveColor(context: android.content.Context, attribute: Int): Int {
            val value = android.util.TypedValue()
            context.theme.resolveAttribute(attribute, value, true)
            return if (value.resourceId != 0) androidx.core.content.ContextCompat.getColor(context, value.resourceId) else value.data
        }
    }
}
