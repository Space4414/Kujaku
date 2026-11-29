package ani.dantotsu.parsers

import ani.dantotsu.Lazier
import ani.dantotsu.lazyList
import ani.dantotsu.settings.saving.PrefManager
import ani.dantotsu.settings.saving.PrefName
import eu.kanade.tachiyomi.extension.anime.model.AnimeExtension
import com.space4414.kujaku.anime.source.AnimeSourceRegistry
import com.space4414.kujaku.anime.sources.onetwothreeanime.OneTwoThreeAnimeSource
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first

object AnimeSources : WatchSources() {
    override var list: List<Lazier<BaseParser>> = emptyList()
    var pinnedAnimeSources: List<String> = emptyList()
    var isInitialized = false

    suspend fun init(fromExtensions: StateFlow<List<AnimeExtension.Installed>>) {
        pinnedAnimeSources =
            PrefManager.getNullableVal<List<String>>(PrefName.AnimeSourcesOrder, null)
                ?: emptyList()

        // Initialize with the first value from StateFlow
        val initialExtensions = fromExtensions.first()
        list = sortPinnedAnimeSources(
            createParsersFromExtensions(initialExtensions),
            pinnedAnimeSources
        ) + Lazier(
            { OfflineAnimeParser() },
            "Downloaded"
        )
        isInitialized = true

        // Update as StateFlow emits new values
        fromExtensions.collect { extensions ->
            list = sortPinnedAnimeSources(
                createParsersFromExtensions(extensions),
                pinnedAnimeSources
            ) + Lazier(
                { OfflineAnimeParser() },
                "Downloaded"
            )
        }
    }

    fun performReorderAnimeSources() {
        // Remove the downloaded source from the list to avoid duplicates
        list = list.filter { it.name != "Downloaded" }
        list = sortPinnedAnimeSources(list, pinnedAnimeSources) + Lazier(
            { OfflineAnimeParser() },
            "Downloaded"
        )
    }

    private fun createParsersFromExtensions(extensions: List<AnimeExtension.Installed>): List<Lazier<BaseParser>> {
        // Discover packaged providers, retaining the built-in source if Android
        // resource packaging omits its ServiceLoader entry.
        val registry = AnimeSourceRegistry.discover()
        if (registry.get("onetwothreeanime") == null) {
            registry.register(OneTwoThreeAnimeSource())
        }
        val builtInSources = registry.all()
        val builtInParsers = builtInSources.map { source ->
            Lazier<BaseParser>({ AnimeSourceAnimeParser(source) }, source.name)
        }
        return builtInParsers + extensions.map { extension ->
            val name = extension.name
            Lazier({ DynamicAnimeParser(extension) }, name)
        }
    }

    private fun sortPinnedAnimeSources(
        sources: List<Lazier<BaseParser>>,
        pinnedAnimeSources: List<String>
    ): List<Lazier<BaseParser>> {
        val pinnedNames = pinnedAnimeSources.toSet()
        val orderedPinnedSources = pinnedAnimeSources.distinct().flatMap { name ->
            sources.filter { it.name == name }
        }
        val unpinnedSources = sources.filterNot { it.name in pinnedNames }
        return orderedPinnedSources + unpinnedSources
    }
}


object HAnimeSources : WatchSources() {
    private val aList: List<Lazier<BaseParser>> = lazyList(
    )

    override val list = listOf(aList, AnimeSources.list).flatten()
}
