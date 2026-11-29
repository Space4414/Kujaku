package ani.dantotsu.parsers

/** Opt-in, bounded diagnostics. Never records headers, bodies, or URL queries. */
object AnimeSourceDiagnostics {
    @Volatile var enabled: Boolean = false
        set(value) {
            field = value
            if (!value) clear()
        }

    private const val LIMIT = 100
    private val events = ArrayDeque<String>()

    @Synchronized
    fun record(stage: String, url: String, status: Int? = null) {
        if (!enabled) return
        val safeUrl = runCatching {
            val uri = java.net.URI(url)
            "${uri.scheme}://${uri.host}${uri.path.orEmpty()}"
        }.getOrDefault("[invalid URL]")
        val safeStage = stage.take(64).replace(Regex("[^A-Za-z0-9 _.-]"), "_")
        if (events.size >= LIMIT) events.removeFirst()
        events.addLast("$safeStage | $safeUrl | ${status ?: "unknown"}")
    }

    @Synchronized
    fun report(): String = events.joinToString("\n")

    @Synchronized
    fun clear() = events.clear()
}
