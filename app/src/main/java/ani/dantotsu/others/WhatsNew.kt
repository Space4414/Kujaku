package ani.dantotsu.others

import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import ani.dantotsu.BuildConfig
import ani.dantotsu.Mapper
import ani.dantotsu.R
import ani.dantotsu.buildMarkwon
import ani.dantotsu.client
import ani.dantotsu.settings.saving.PrefManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Displays the published release notes once after the user installs a new Kujaku version.
 * This is intentionally separate from AppUpdater, which offers downloads for newer versions.
 */
object WhatsNew {
    private const val PREF_PREFIX = "kujaku_whats_new_shown_"

    fun showIfNeeded(activity: FragmentActivity) {
        val installedVersion = BuildConfig.VERSION_NAME
        if (BuildConfig.BUILD_TYPE !in setOf("beta", "release")) return
        if (PrefManager.getCustomVal(PREF_PREFIX + installedVersion, false)) return

        activity.lifecycleScope.launch {
            // Let the main screen finish attaching before presenting a bottom sheet.
            delay(1200)
            if (activity.isFinishing || activity.isDestroyed) return@launch

            val releaseVersion = installedVersion.removeSuffix("-beta").substringBefore(" - Beta").trim()
            val tag = if (BuildConfig.BUILD_TYPE == "beta") {
                "beta-v$releaseVersion"
            } else {
                "v$releaseVersion"
            }

            val notes = withContext(Dispatchers.IO) {
                runCatching {
                    client.get("https://api.github.com/repos/Space4414/Kujaku/releases/tags/$tag")
                        .parsed<GithubRelease>().body
                        ?.takeIf { it.isNotBlank() }
                }.getOrNull()
            } ?: return@launch

            if (activity.isFinishing || activity.isDestroyed ||
                activity.supportFragmentManager.isStateSaved ||
                activity.supportFragmentManager.findFragmentByTag("kujaku_whats_new") != null
            ) return@launch

            val dialog = CustomBottomDialog.newInstance().apply {
                setTitleText(activity.getString(R.string.whats_new_title, releaseVersion))
                addView(TextView(activity).apply {
                    val markwon = buildMarkwon(activity, false)
                    markwon.setMarkdown(this, notes)
                    setTextIsSelectable(true)
                })
                setPositiveButton(activity.getString(R.string.whats_new_close)) {
                    dismiss()
                }
            }
            dialog.show(activity.supportFragmentManager, "kujaku_whats_new")
            // Only mark it as shown after the release notes were successfully displayed.
            PrefManager.setCustomVal(PREF_PREFIX + installedVersion, true)
        }
    }

    @Serializable
    private data class GithubRelease(
        @SerialName("tag_name") val tagName: String,
        val body: String? = null
    )
}
