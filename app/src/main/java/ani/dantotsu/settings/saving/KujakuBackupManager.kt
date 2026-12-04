package ani.dantotsu.settings.saving

import android.content.Context
import ani.dantotsu.home.KotatsuContinueEntry
import ani.dantotsu.home.KotatsuContinueReading
import ani.dantotsu.settings.saving.internal.Location
import ani.dantotsu.settings.saving.internal.PreferencePackager
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken

/**
 * Portable, versioned Kujaku backup. Device paths and authentication/security
 * preferences are intentionally excluded; Kotatsu reading history is merged on restore.
 */
object KujakuBackupManager {
    private const val FORMAT = "kujaku-backup"
    private const val VERSION = 1
    private const val MAX_HISTORY_ENTRIES = 10000

    private val gson = Gson()
    private val historyType = object : TypeToken<List<KotatsuContinueEntry>>() {}.type
    private val portableLocations = listOf(
        Location.General,
        Location.UI,
        Location.Player,
        // Reader and NovelReader share the same SharedPreferences file in PrefManager.
        Location.Reader,
    )
    private val allowedTypes = setOf(
        "kotlin.Boolean",
        "kotlin.Int",
        "kotlin.Float",
        "kotlin.Long",
        "kotlin.String",
        "java.util.HashSet",
    )

    data class RestoreSummary(
        val settingsCategories: Int,
        val importedManga: Int,
        val totalReadingHistory: Int,
    )

    fun export(context: Context): String {
        val backup = JsonObject().apply {
            addProperty("format", FORMAT)
            addProperty("version", VERSION)
            addProperty("createdAt", System.currentTimeMillis())
            add("settings", JsonParser.parseString(PrefManager.exportAllPrefs(portableLocations)))
            add("kotatsuReading", gson.toJsonTree(KotatsuContinueReading.getAll(context)))
        }
        return gson.toJson(backup)
    }

    fun restore(context: Context, json: String): RestoreSummary {
        val root = JsonParser.parseString(json).asJsonObject
        require(root.get("format")?.asString == FORMAT) { "This is not a Kujaku backup." }
        val version = root.get("version")?.asInt
            ?: throw IllegalArgumentException("Backup version is missing.")
        require(version == VERSION) { "This backup version is not supported by this Kujaku build." }

        val settings = root.get("settings")
        require(settings != null && settings.isJsonObject) { "Backup settings are missing or invalid." }
        val settingsObject = settings.asJsonObject
        validateSettings(settingsObject)

        val historyElement = root.get("kotatsuReading")
        require(historyElement == null || historyElement.isJsonArray) {
            "Kotatsu reading history is invalid."
        }
        val historyArray = historyElement?.asJsonArray ?: JsonArray()
        require(historyArray.size() <= MAX_HISTORY_ENTRIES) { "Backup contains too many reading-history entries." }
        historyArray.forEach { item ->
            require(item.isJsonObject) { "A reading-history entry is malformed." }
            val record = item.asJsonObject
            val requiredStrings = listOf("sourceKey", "parserName", "sourceTitle", "title")
            require(requiredStrings.all { field ->
                val value = record.get(field)
                value != null && value.isJsonPrimitive &&
                    value.asJsonPrimitive.isString && value.asString.isNotBlank()
            }) { "A reading-history entry is missing required source or title information." }
            val mediaId = record.get("mediaId")
            require(mediaId != null && mediaId.isJsonPrimitive && mediaId.asJsonPrimitive.isNumber) {
                "A reading-history entry has an invalid manga identifier."
            }
            val genres = record.get("genres")
            val alternativeTitles = record.get("alternativeTitles")
            require(genres != null && genres.isJsonArray &&
                genres.asJsonArray.all { it.isJsonPrimitive && it.asJsonPrimitive.isString } &&
                alternativeTitles != null && alternativeTitles.isJsonArray &&
                alternativeTitles.asJsonArray.all { it.isJsonPrimitive && it.asJsonPrimitive.isString }
            ) { "A reading-history entry contains invalid manga metadata." }
        }

        // Deserialize and validate every record before changing any local preferences.
        val imported = gson.fromJson<List<KotatsuContinueEntry>>(historyArray, historyType).orEmpty()
        imported.forEach { entry ->
            require(entry.page >= 1L && entry.totalPages >= 0L) {
                "A reading-history entry contains an invalid page position."
            }
        }

        check(PreferencePackager.unpack(settingsObject.toString(), clearExisting = false)) {
            "Kujaku could not restore the settings in this backup."
        }
        KotatsuContinueReading.merge(context, imported)

        return RestoreSummary(
            settingsCategories = settingsObject.size(),
            importedManga = imported.size,
            totalReadingHistory = KotatsuContinueReading.getAll(context).size,
        )
    }

    private fun validateSettings(settings: JsonObject) {
        val allowedLocations = portableLocations.map { it.name }.toSet()
        require(settings.size() > 0 && settings.keySet().all { it in allowedLocations }) {
            "Backup contains unsupported or protected settings."
        }
        settings.entrySet().forEach { (_, locationValue) ->
            require(locationValue.isJsonObject) { "A settings category is malformed." }
            locationValue.asJsonObject.entrySet().forEach { (_, preferenceValue) ->
                require(preferenceValue.isJsonObject) { "A preference entry is malformed." }
                val preference = preferenceValue.asJsonObject
                val type = preference.get("type")?.takeUnless { it.isJsonNull }?.asString
                val value = preference.get("value")
                require(type != null && type in allowedTypes && value != null && !value.isJsonNull) {
                    "Backup contains an unsupported preference value."
                }
                val validValue = when (type) {
                    "kotlin.Boolean" -> value.isJsonPrimitive && value.asJsonPrimitive.isBoolean
                    "kotlin.Int", "kotlin.Float", "kotlin.Long" ->
                        value.isJsonPrimitive && value.asJsonPrimitive.isNumber
                    "kotlin.String" -> value.isJsonPrimitive && value.asJsonPrimitive.isString
                    "java.util.HashSet" -> value.isJsonArray
                    else -> false
                }
                require(validValue) { "Backup contains an invalid preference value." }
            }
        }
    }
}
