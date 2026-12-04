package ani.dantotsu.home

import android.content.Context
import android.view.Gravity
import android.graphics.Color
import android.graphics.Typeface
import android.widget.TextView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.recyclerview.widget.RecyclerView
import ani.dantotsu.R
import ani.dantotsu.databinding.ItemMediaCompactBinding
import ani.dantotsu.loadImage
import com.bumptech.glide.Glide
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import androidx.core.content.ContextCompat
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/** A source manga and its last native-reader position. */
data class KotatsuContinueEntry(
    val mediaId: Int,
    val sourceKey: String,
    val parserName: String,
    val sourceTitle: String,
    val title: String,
    val cover: String?,
    val description: String?,
    val genres: List<String>,
    val alternativeTitles: List<String>,
    val author: String?,
    val status: String?,
    val rating: Int?,
    val chapterCount: Int?,
    val sourceIcon: String?,
    val isAdult: Boolean,
    val chapterLink: String? = null,
    val chapterNumber: String? = null,
    val chapterTitle: String? = null,
    val page: Long = 1L,
    val totalPages: Long = 0L,
    val lastOpened: Long = System.currentTimeMillis(),
)

object KotatsuContinueReading {
    private const val PREFS = "kotatsu_continue_reading"
    private const val KEY_ENTRIES = "entries"
    private val gson = Gson()
    private val listType = object : TypeToken<List<KotatsuContinueEntry>>() {}.type

    /** Complete local history. Used by backup/restore and progress updates. */
    fun getAll(context: Context): List<KotatsuContinueEntry> =
        runCatching {
            gson.fromJson<List<KotatsuContinueEntry>>(
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_ENTRIES, null),
                listType,
            ).orEmpty()
        }.getOrDefault(emptyList()).sortedByDescending { it.lastOpened }

    /** Keep the Home carousel compact without discarding older reading history. */
    fun get(context: Context): List<KotatsuContinueEntry> = getAll(context).take(30)

    fun remember(context: Context, entry: KotatsuContinueEntry) {
        val entries = getAll(context).filterNot {
            it.mediaId == entry.mediaId && it.sourceKey == entry.sourceKey
        }
        save(context, (listOf(entry) + entries).sortedByDescending { it.lastOpened })
    }

    /** Merge imported history without replacing newer progress already on this device. */
    fun merge(context: Context, imported: List<KotatsuContinueEntry>) {
        if (imported.isEmpty()) return
        val merged = (getAll(context) + imported)
            .groupBy { "${it.sourceKey}:${it.mediaId}" }
            .values
            .mapNotNull { entries -> entries.maxByOrNull { it.lastOpened } }
            .sortedByDescending { it.lastOpened }
        save(context, merged)
    }

    fun updateProgress(
        context: Context,
        mediaId: Int,
        chapterLink: String,
        chapterNumber: String,
        chapterTitle: String?,
        page: Long,
        totalPages: Long,
    ) {
        val entries = getAll(context)
        val index = entries.indexOfFirst { it.mediaId == mediaId }
        if (index < 0) return
        val current = entries[index]
        if (current.chapterLink == chapterLink && current.page == page &&
            current.totalPages == totalPages && current.chapterNumber == chapterNumber
        ) return
        val updated = entries.toMutableList()
        updated[index] = updated[index].copy(
            chapterLink = chapterLink,
            chapterNumber = chapterNumber,
            chapterTitle = chapterTitle,
            page = page.coerceAtLeast(1L),
            totalPages = totalPages.coerceAtLeast(0L),
            lastOpened = System.currentTimeMillis(),
        )
        save(context, updated.sortedByDescending { it.lastOpened })
    }

    private fun save(context: Context, entries: List<KotatsuContinueEntry>) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ENTRIES, gson.toJson(entries))
            .apply()
    }
}

/**
 * Keeps the independent manga-reading experience available after the user
 * chooses to continue without AniList, including after a later logout.
 */
object LocalReadingMode {
    private const val PREFS = "kujaku_local_reading"
    private const val KEY_ENABLED = "enabled"

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)

    fun shouldShowHome(context: Context): Boolean =
        isEnabled(context) || KotatsuContinueReading.get(context).isNotEmpty()

    fun enable(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, true)
            .apply()
    }
}

class KotatsuContinueAdapter(
    private val onClick: (KotatsuContinueEntry) -> Unit,
) : RecyclerView.Adapter<KotatsuContinueAdapter.Holder>() {
    private val items = mutableListOf<KotatsuContinueEntry>()

    fun submit(entries: List<KotatsuContinueEntry>) {
        items.clear()
        items.addAll(entries)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): Holder {
        val binding = ItemMediaCompactBinding.inflate(
            android.view.LayoutInflater.from(parent.context), parent, false
        )
        val badge = ImageView(parent.context).apply {
            layoutParams = FrameLayout.LayoutParams(
                (26 * parent.resources.displayMetrics.density).toInt(),
                (26 * parent.resources.displayMetrics.density).toInt(),
                Gravity.TOP or Gravity.START,
            ).apply {
                val margin = (6 * parent.resources.displayMetrics.density).toInt()
                setMargins(margin, margin, 0, 0)
            }
            val value = TypedValue()
            parent.context.theme.resolveAttribute(com.google.android.material.R.attr.colorSurface, value, true)
            val backgroundColor = if (value.resourceId != 0) ContextCompat.getColor(parent.context, value.resourceId) else value.data
            background = GradientDrawable().apply {
                setColor(backgroundColor)
                cornerRadius = 8 * parent.resources.displayMetrics.density
            }
            setPadding(4, 4, 4, 4)
            scaleType = ImageView.ScaleType.FIT_CENTER
            elevation = 10 * parent.resources.displayMetrics.density
            contentDescription = parent.context.getString(R.string.explore_source_badge_description)
        }
        binding.itemCompactCard.addView(badge)
        val adultBadge = TextView(parent.context).apply {
            text = "18+"
            textSize = 10f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                val accent = TypedValue()
                parent.context.theme.resolveAttribute(com.google.android.material.R.attr.colorError, accent, true)
                val badgeColor = if (accent.resourceId != 0) ContextCompat.getColor(parent.context, accent.resourceId) else accent.data
                setColor(badgeColor)
                cornerRadius = 8 * parent.resources.displayMetrics.density
            }
            layoutParams = FrameLayout.LayoutParams(
                (34 * parent.resources.displayMetrics.density).toInt(),
                (24 * parent.resources.displayMetrics.density).toInt(),
                Gravity.TOP or Gravity.END,
            ).apply {
                val margin = (6 * parent.resources.displayMetrics.density).toInt()
                setMargins(0, margin, margin, 0)
            }
            elevation = 10 * parent.resources.displayMetrics.density
            contentDescription = "18+ adult content"
        }
        binding.itemCompactCard.addView(adultBadge)
        return Holder(binding, badge, adultBadge)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val entry = items[position]
        holder.binding.itemCompactImage.loadImage(entry.cover)
        holder.adultBadge.visibility = if (entry.isAdult) View.VISIBLE else View.GONE
        holder.binding.itemCompactTitle.text = entry.title
        holder.binding.itemCompactScoreBG.visibility = View.GONE
        holder.binding.itemCompactOngoing.visibility =
            if (entry.status.equals("ONGOING", ignoreCase = true) ||
                entry.status.equals("RELEASING", ignoreCase = true)
            ) View.VISIBLE else View.GONE
        holder.binding.itemCompactType.visibility = View.GONE

        // Kotatsu entries do not have AniList list progress, but we know the
        // last chapter opened and the source's chapter total.
        val currentChapter = entry.chapterNumber
            ?.substringAfterLast(" ")
            ?.toFloatOrNull()
            ?.let { if (it % 1f == 0f) it.toInt().toString() else it.toString() }
        holder.binding.itemCompactUserProgress.text = currentChapter ?: "—"
        holder.binding.itemCompactTotal.text = " | ${entry.chapterCount?.toString() ?: "?"}"
        holder.binding.itemCompactProgressContainer.visibility =
            if (entry.chapterNumber.isNullOrBlank()) View.GONE else View.VISIBLE
        if (entry.sourceIcon.isNullOrBlank()) {
            Glide.with(holder.sourceBadge).clear(holder.sourceBadge)
            holder.sourceBadge.setImageResource(R.drawable.ic_round_book_24)
            val tint = TypedValue()
            holder.sourceBadge.context.theme.resolveAttribute(com.google.android.material.R.attr.colorPrimary, tint, true)
            holder.sourceBadge.imageTintList = android.content.res.ColorStateList.valueOf(
                if (tint.resourceId != 0) ContextCompat.getColor(holder.sourceBadge.context, tint.resourceId) else tint.data
            )
        } else {
            Glide.with(holder.sourceBadge).load(entry.sourceIcon).centerInside().into(holder.sourceBadge)
        }
        holder.binding.root.setOnClickListener { onClick(entry) }
    }

    override fun onViewRecycled(holder: Holder) {
        Glide.with(holder.sourceBadge).clear(holder.sourceBadge)
        super.onViewRecycled(holder)
    }

    override fun getItemCount(): Int = items.size

    class Holder(
        val binding: ItemMediaCompactBinding,
        val sourceBadge: ImageView,
        val adultBadge: TextView,
    ) : RecyclerView.ViewHolder(binding.root)
}
