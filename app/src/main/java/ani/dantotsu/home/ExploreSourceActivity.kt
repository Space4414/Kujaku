package ani.dantotsu.home

import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.cardview.widget.CardView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import ani.dantotsu.R
import ani.dantotsu.media.Media
import ani.dantotsu.media.MediaDetailsActivity
import ani.dantotsu.media.Selected
import ani.dantotsu.media.manga.Manga
import ani.dantotsu.parsers.HMangaSources
import ani.dantotsu.parsers.KotatsuMangaParser
import ani.dantotsu.parsers.MangaSources
import ani.dantotsu.parsers.ShowResponse
import ani.dantotsu.parsers.kotatsu.KotatsuSources
import ani.dantotsu.settings.saving.PrefManager
import com.bumptech.glide.Glide
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Search and browse a single enabled Kotatsu source. */
class ExploreSourceActivity : AppCompatActivity() {
    private lateinit var parser: KotatsuMangaParser
    private lateinit var resultsAdapter: ResultsAdapter
    private lateinit var searchInput: EditText
    private lateinit var progress: ProgressBar
    private lateinit var message: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sourceName = intent.getStringExtra(EXTRA_SOURCE_NAME) ?: run { finish(); return }
        val source = KotatsuSources.source(sourceName) ?: run { finish(); return }
        parser = KotatsuMangaParser(source)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(18), dp(18), dp(12))
            setBackgroundColor(color(com.google.android.material.R.attr.colorBackground))
        }
        val toolbar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        toolbar.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_round_arrow_back_ios_new_24)
            imageTintList = android.content.res.ColorStateList.valueOf(color(com.google.android.material.R.attr.colorOnBackground))
            contentDescription = getString(R.string.back); setPadding(dp(8), dp(8), dp(16), dp(8))
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        toolbar.addView(TextView(this).apply {
            text = source.title; textSize = 21f; setTypeface(typeface, Typeface.BOLD)
            setTextColor(color(com.google.android.material.R.attr.colorOnBackground))
        })
        root.addView(toolbar)
        root.addView(TextView(this).apply {
            text = getString(R.string.explore_source_hint, source.locale.ifBlank { "Multi-language" })
            textSize = 13f; setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant))
            setPadding(0, dp(2), 0, dp(16))
        })
        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = rounded(color(com.google.android.material.R.attr.colorSurface), dp(22))
            setPadding(dp(16), 0, dp(12), 0)
        }
        searchInput = EditText(this).apply {
            hint = getString(R.string.explore_search_hint, source.title); singleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setTextColor(color(com.google.android.material.R.attr.colorOnSurface))
            setHintTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant))
            setBackgroundColor(android.graphics.Color.TRANSPARENT); textSize = 15f
            layoutParams = LinearLayout.LayoutParams(0, dp(54), 1f)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) { search(searchInput.text.toString().trim()); true } else false
            }
        }
        searchRow.addView(searchInput)
        searchRow.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_round_search_24)
            imageTintList = android.content.res.ColorStateList.valueOf(color(com.google.android.material.R.attr.colorPrimary))
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setOnClickListener { search(searchInput.text.toString().trim()) }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        root.addView(searchRow)

        val content = FrameLayout(this).apply { layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f) }
        val list = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@ExploreSourceActivity, 3); overScrollMode = RecyclerView.OVER_SCROLL_NEVER
            setPadding(0, dp(12), 0, dp(90)); clipToPadding = false
        }
        resultsAdapter = ResultsAdapter { openManga(it) }; list.adapter = resultsAdapter; content.addView(list)
        progress = ProgressBar(this).apply { visibility = android.view.View.GONE }
        content.addView(progress, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER))
        message = TextView(this).apply {
            text = getString(R.string.explore_search_prompt); textSize = 14f; gravity = Gravity.CENTER
            setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant)); setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        content.addView(message, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(content); setContentView(root)
    }

    private fun search(query: String) {
        if (query.isBlank()) {
            message.text = getString(R.string.explore_search_prompt); message.isVisible = true
            resultsAdapter.submit(emptyList()); return
        }
        progress.isVisible = true; message.isVisible = false
        lifecycleScope.launch {
            val results = withContext(Dispatchers.IO) { parser.search(query) }
            progress.isVisible = false; resultsAdapter.submit(results)
            message.text = if (results.isEmpty()) getString(R.string.explore_no_results) else getString(R.string.explore_results_count, results.size)
            message.isVisible = results.isEmpty()
        }
    }

    private fun openManga(result: ShowResponse) {
        MangaSources.refreshKotatsuSources()
        val sources = if (parser.isNSFW) HMangaSources else MangaSources
        val sourceIndex = sources.names.indexOf(parser.name)
        if (sourceIndex < 0) { message.text = getString(R.string.explore_source_unavailable); message.isVisible = true; return }
        val hash = (intent.getStringExtra(EXTRA_SOURCE_NAME) + ":" + result.link).hashCode().toLong()
        val mediaId = (-(kotlin.math.abs(hash) % (Int.MAX_VALUE - 1))).toInt().coerceAtMost(-2)
        val media = Media(
            manga = Manga(), id = mediaId, name = result.name, nameRomaji = result.name,
            userPreferredName = result.name, cover = result.sManga?.thumbnail_url,
            isAdult = parser.isNSFW, format = "MANGA", source = parser.name,
            description = result.sManga?.description
        )
        val selected = Selected(window = 0, sourceIndex = sourceIndex)
        media.selected = selected; PrefManager.setCustomVal("Selected-$mediaId", selected)
        sources.saveResponse(sourceIndex, mediaId, result)
        startActivity(Intent(this, MediaDetailsActivity::class.java)
            .putExtra("media", media).putExtra(MediaDetailsActivity.EXTRA_EXPLORE_SOURCE, parser.name)
            .putExtra(MediaDetailsActivity.EXTRA_EXPLORE_SOURCE_INDEX, sourceIndex))
    }

    private inner class ResultsAdapter(private val onClick: (ShowResponse) -> Unit) : RecyclerView.Adapter<ResultsAdapter.Holder>() {
        private val items = mutableListOf<ShowResponse>()
        fun submit(results: List<ShowResponse>) { items.clear(); items.addAll(results); notifyDataSetChanged() }
        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): Holder {
            val card = CardView(parent.context).apply {
                radius = dp(16).toFloat(); cardElevation = 0f
                setCardBackgroundColor(color(com.google.android.material.R.attr.colorSurface))
                layoutParams = RecyclerView.LayoutParams(RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.WRAP_CONTENT)
                    .apply { setMargins(dp(5), dp(6), dp(5), dp(10)) }
            }
            val box = LinearLayout(parent.context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(7), dp(7), dp(7), dp(10)) }
            val cover = ImageView(parent.context).apply {
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(154))
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = rounded(color(com.google.android.material.R.attr.colorSurfaceVariant), dp(12)); clipToOutline = true
            }
            val name = TextView(parent.context).apply {
                textSize = 12f; maxLines = 2; setTypeface(typeface, Typeface.BOLD)
                setTextColor(color(com.google.android.material.R.attr.colorOnSurface)); setPadding(dp(2), dp(8), dp(2), 0)
            }
            box.addView(cover); box.addView(name); card.addView(box)
            return Holder(card, cover, name)
        }
        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]; holder.name.text = item.name
            Glide.with(holder.cover).load(item.sManga?.thumbnail_url)
                .placeholder(R.drawable.ic_round_import_contacts_24).error(R.drawable.ic_round_import_contacts_24).into(holder.cover)
            holder.itemView.setOnClickListener { onClick(item) }
        }
        override fun getItemCount() = items.size
        inner class Holder(item: android.view.View, val cover: ImageView, val name: TextView) : RecyclerView.ViewHolder(item)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun color(attribute: Int): Int {
        val value = TypedValue(); theme.resolveAttribute(attribute, value, true)
        return if (value.resourceId != 0) ContextCompat.getColor(this, value.resourceId) else value.data
    }
    private fun rounded(value: Int, radius: Int) = GradientDrawable().apply { setColor(value); cornerRadius = radius.toFloat() }
    companion object { const val EXTRA_SOURCE_NAME = "explore_source_name" }
}
