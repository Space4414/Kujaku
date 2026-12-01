package ani.dantotsu.home

import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.cardview.widget.CardView
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import ani.dantotsu.R
import ani.dantotsu.parsers.KotatsuMangaParser
import ani.dantotsu.parsers.kotatsu.KotatsuSources
import ani.dantotsu.parsers.kotatsu.KotatsuSourcePicker
import com.bumptech.glide.Glide
import org.koitharu.kotatsu.parsers.model.MangaParserSource

/** Source-first manga discovery, powered by the user's enabled Kotatsu parsers. */
class ExploreFragment : Fragment() {
    private lateinit var sourceAdapter: SourceAdapter
    private lateinit var sourceGrid: RecyclerView
    private lateinit var emptyState: TextView

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val context = requireContext()
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(100))
            setBackgroundColor(resolveColor(com.google.android.material.R.attr.colorBackground))
        }
        root.addView(TextView(context).apply {
            text = getString(R.string.explore)
            textSize = 28f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(resolveColor(com.google.android.material.R.attr.colorOnBackground))
        })
        root.addView(TextView(context).apply {
            text = getString(R.string.explore_subtitle)
            textSize = 14f
            setTextColor(resolveColor(com.google.android.material.R.attr.colorOnSurface))
            setPadding(0, dp(4), 0, dp(22))
        })
        val section = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        section.addView(TextView(context).apply {
            text = getString(R.string.explore_enabled_sources)
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(resolveColor(com.google.android.material.R.attr.colorOnBackground))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        section.addView(TextView(context).apply {
            text = getString(R.string.explore_manage)
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(resolveColor(com.google.android.material.R.attr.colorPrimary))
            setPadding(dp(12), dp(8), dp(4), dp(8))
            setOnClickListener { KotatsuSourcePicker.show(requireActivity()) {
                ani.dantotsu.parsers.MangaSources.refreshKotatsuSources()
                refreshSources()
            } }
        })
        root.addView(section)
        sourceGrid = RecyclerView(context).apply {
            layoutManager = GridLayoutManager(context, 3)
            isNestedScrollingEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        sourceAdapter = SourceAdapter { source ->
            startActivity(Intent(requireContext(), ExploreSourceActivity::class.java)
                .putExtra(ExploreSourceActivity.EXTRA_SOURCE_NAME, source.name))
        }
        sourceGrid.adapter = sourceAdapter
        root.addView(sourceGrid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        emptyState = TextView(context).apply {
            text = getString(R.string.explore_empty_sources)
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(resolveColor(com.google.android.material.R.attr.colorOnSurface))
            setPadding(dp(20), dp(36), dp(20), dp(36))
            background = roundedBackground(resolveColor(com.google.android.material.R.attr.colorSurface), dp(20))
            visibility = View.GONE
        }
        root.addView(emptyState, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        return NestedScrollView(context).apply {
            isFillViewport = true
            addView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    override fun onResume() { super.onResume(); refreshSources() }

    private fun refreshSources() {
        if (!this::sourceAdapter.isInitialized) return
        val enabled = KotatsuSources.enabledNames().toSet()
        val sources = KotatsuSources.all.filter { it.name in enabled }
        sourceAdapter.submit(sources)
        sourceGrid.visibility = if (sources.isEmpty()) View.GONE else View.VISIBLE
        emptyState.visibility = if (sources.isEmpty()) View.VISIBLE else View.GONE
    }

    private inner class SourceAdapter(private val onClick: (MangaParserSource) -> Unit) : RecyclerView.Adapter<SourceAdapter.Holder>() {
        private val items = mutableListOf<MangaParserSource>()
        fun submit(sources: List<MangaParserSource>) { items.clear(); items.addAll(sources); notifyDataSetChanged() }
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val context = parent.context
            val card = CardView(context).apply {
                radius = dp(20).toFloat(); cardElevation = 0f; useCompatPadding = false
                setCardBackgroundColor(resolveColor(com.google.android.material.R.attr.colorSurface))
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(126)).apply { setMargins(dp(4), dp(8), dp(4), dp(8)) }
            }
            val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(8), dp(12), dp(8), dp(10)) }
            val icon = ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = roundedBackground(resolveColor(com.google.android.material.R.attr.colorSurface), dp(14))
                clipToOutline = true
                setImageResource(R.drawable.ic_round_import_contacts_24)
                imageTintList = android.content.res.ColorStateList.valueOf(resolveColor(com.google.android.material.R.attr.colorPrimary))
            }
            val name = TextView(context).apply {
                textSize = 12f; maxLines = 1; gravity = Gravity.CENTER; setTypeface(typeface, Typeface.BOLD)
                setTextColor(resolveColor(com.google.android.material.R.attr.colorOnSurface)); setPadding(0, dp(8), 0, 0)
            }
            val locale = TextView(context).apply {
                textSize = 10f; gravity = Gravity.CENTER
                setTextColor(resolveColor(com.google.android.material.R.attr.colorOnSurface)); setPadding(0, dp(2), 0, 0)
            }
            content.addView(icon)
            content.addView(name, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            content.addView(locale); card.addView(content)
            return Holder(card, icon, name, locale)
        }
        override fun onBindViewHolder(holder: Holder, position: Int) {
            val source = items[position]
            holder.name.text = source.title
            holder.locale.text = source.locale.ifBlank { "Multi-language" }
            holder.itemView.setOnClickListener { onClick(source) }
            val host = runCatching { KotatsuMangaParser(source).hostUrl }.getOrNull().orEmpty()
            val domain = Uri.parse(if (host.startsWith("http")) host else "https://" + host).host
            if (!domain.isNullOrBlank()) {
                val favicon = "https://www.google.com/s2/favicons?domain=" + Uri.encode(domain) + "&sz=128"
                Glide.with(holder.icon).load(favicon).placeholder(R.drawable.ic_round_import_contacts_24)
                    .error(R.drawable.ic_round_import_contacts_24).into(holder.icon)
            }
        }
        override fun getItemCount() = items.size
        inner class Holder(item: View, val icon: ImageView, val name: TextView, val locale: TextView) : RecyclerView.ViewHolder(item)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun resolveColor(attribute: Int): Int {
        val value = TypedValue()
        requireContext().theme.resolveAttribute(attribute, value, true)
        return if (value.resourceId != 0) ContextCompat.getColor(requireContext(), value.resourceId) else value.data
    }
    private fun roundedBackground(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = radius.toFloat() }
}
