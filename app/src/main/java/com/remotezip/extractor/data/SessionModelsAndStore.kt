package com.remotezip.extractor.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

enum class ExtractorMode {
    SINGLE,
    MULTI
}

enum class LinkHealth {
    OK,
    EXPIRED,
    FAILED,
    UNCHECKED
}

data class MultiLinkEntry(
    val url: String,
    val health: LinkHealth = LinkHealth.UNCHECKED,
    val episodeCount: Int = 0
)

data class SingleRecentItem(
    val id: String,
    val url: String,
    val fileName: String,
    val domain: String,
    val completedEpisodes: Int,
    val totalEpisodes: Int,
    val updatedAt: Long
)

data class MultiRecentSession(
    val id: String,
    val sessionName: String,
    val links: List<MultiLinkEntry>,
    val completedEpisodes: Int,
    val totalEpisodes: Int,
    val updatedAt: Long
)

object SessionNameHelper {
    private val SHOW_SEASON_REGEX = Regex(
        pattern = """(?i)([a-z0-9][a-z0-9 ._-]{1,40}?)[ ._-]*(?:s|season)[ ._-]*0?(\d{1,2})\b"""
    )

    fun detectSessionName(urls: List<String>, archiveNames: List<String> = emptyList()): String {
        val candidate = archiveNames.firstOrNull { it.isNotBlank() }
            ?: urls.firstOrNull()?.substringAfterLast('/')?.substringBefore('?')
            ?: return "Season 01"

        val cleanRaw = candidate
            .removeSuffix(".zip")
            .removeSuffix(".ZIP")
            .replace(Regex("""\[[^\]]*]"""), " ")
            .replace(Regex("""\([^)]*\)"""), " ")
            .replace('_', ' ')
            .replace('.', ' ')
            .replace(Regex("""\s+"""), " ")
            .trim()

        val match = SHOW_SEASON_REGEX.find(cleanRaw)
        if (match != null) {
            val rawShow = match.groupValues[1].trim(' ', '-', '_')
            val seasonNum = match.groupValues[2].padStart(2, '0')
            val titleCaseShow = rawShow.split(' ')
                .filter { it.isNotBlank() }
                .joinToString(" ") { word ->
                    word.lowercase().replaceFirstChar { it.titlecase() }
                }
            if (titleCaseShow.isNotBlank()) {
                return "$titleCaseShow S$seasonNum"
            }
        }

        return sanitizeFolderName(cleanRaw).ifBlank { "Merged Season" }
    }

    fun sanitizeFolderName(input: String): String {
        return input
            .replace(Regex("""[/\\:*?"<>|]"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }
}

class RecentSessionStore(context: Context) {
    private val prefs = context.getSharedPreferences("remotezip_sessions_v2", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_SINGLE_RECENT = "single_recent_list"
        private const val KEY_MULTI_RECENT = "multi_recent_list"
        private const val KEY_HAS_SEEN_WELCOME = "has_seen_welcome_v2"
        private const val MAX_ITEMS = 30
    }

    var hasSeenWelcome: Boolean
        get() = prefs.getBoolean(KEY_HAS_SEEN_WELCOME, false)
        set(value) = prefs.edit().putBoolean(KEY_HAS_SEEN_WELCOME, value).apply()

    // --- SINGLE RECENT ---

    fun getSingleRecents(): List<SingleRecentItem> {
        val raw = prefs.getString(KEY_SINGLE_RECENT, "[]") ?: "[]"
        val arr = JSONArray(raw)
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                add(
                    SingleRecentItem(
                        id = obj.getString("id"),
                        url = obj.getString("url"),
                        fileName = obj.getString("fileName"),
                        domain = obj.optString("domain", ""),
                        completedEpisodes = obj.optInt("completedEpisodes", 0),
                        totalEpisodes = obj.optInt("totalEpisodes", 0),
                        updatedAt = obj.optLong("updatedAt", 0L)
                    )
                )
            }
        }.sortedByDescending { it.updatedAt }
    }

    fun saveSingleRecent(item: SingleRecentItem) {
        val current = getSingleRecents().filterNot { it.url == item.url || it.id == item.id }.toMutableList()
        current.add(0, item.copy(updatedAt = System.currentTimeMillis()))
        val trimmed = current.take(MAX_ITEMS)
        val arr = JSONArray()
        trimmed.forEach { entry ->
            arr.put(JSONObject().apply {
                put("id", entry.id)
                put("url", entry.url)
                put("fileName", entry.fileName)
                put("domain", entry.domain)
                put("completedEpisodes", entry.completedEpisodes)
                put("totalEpisodes", entry.totalEpisodes)
                put("updatedAt", entry.updatedAt)
            })
        }
        prefs.edit().putString(KEY_SINGLE_RECENT, arr.toString()).apply()
    }

    fun deleteSingleRecent(id: String) {
        val updated = getSingleRecents().filterNot { it.id == id }
        val arr = JSONArray()
        updated.forEach { entry ->
            arr.put(JSONObject().apply {
                put("id", entry.id)
                put("url", entry.url)
                put("fileName", entry.fileName)
                put("domain", entry.domain)
                put("completedEpisodes", entry.completedEpisodes)
                put("totalEpisodes", entry.totalEpisodes)
                put("updatedAt", entry.updatedAt)
            })
        }
        prefs.edit().putString(KEY_SINGLE_RECENT, arr.toString()).apply()
    }

    // --- MULTI RECENT ---

    fun getMultiRecents(): List<MultiRecentSession> {
        val raw = prefs.getString(KEY_MULTI_RECENT, "[]") ?: "[]"
        val arr = JSONArray(raw)
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val linksArr = obj.optJSONArray("links") ?: JSONArray()
                val links = buildList {
                    for (j in 0 until linksArr.length()) {
                        val lObj = linksArr.getJSONObject(j)
                        add(
                            MultiLinkEntry(
                                url = lObj.getString("url"),
                                health = runCatching {
                                    LinkHealth.valueOf(lObj.optString("health", "UNCHECKED"))
                                }.getOrDefault(LinkHealth.UNCHECKED),
                                episodeCount = lObj.optInt("episodeCount", 0)
                            )
                        )
                    }
                }
                add(
                    MultiRecentSession(
                        id = obj.getString("id"),
                        sessionName = obj.getString("sessionName"),
                        links = links,
                        completedEpisodes = obj.optInt("completedEpisodes", 0),
                        totalEpisodes = obj.optInt("totalEpisodes", 0),
                        updatedAt = obj.optLong("updatedAt", 0L)
                    )
                )
            }
        }.sortedByDescending { it.updatedAt }
    }

    fun isMultiNameTaken(name: String, excludeSessionId: String? = null): Boolean {
        val normalized = SessionNameHelper.sanitizeFolderName(name).lowercase()
        if (normalized.isBlank()) return false
        return getMultiRecents().any {
            it.id != excludeSessionId &&
                SessionNameHelper.sanitizeFolderName(it.sessionName).lowercase() == normalized
        }
    }

    fun saveMultiRecent(session: MultiRecentSession) {
        val cleanName = SessionNameHelper.sanitizeFolderName(session.sessionName).ifBlank { "Merged Season" }
        val current = getMultiRecents().filterNot { it.id == session.id }.toMutableList()
        current.add(0, session.copy(sessionName = cleanName, updatedAt = System.currentTimeMillis()))
        persistMultiList(current.take(MAX_ITEMS))
    }

    fun renameMultiRecent(id: String, newName: String) {
        val cleanName = SessionNameHelper.sanitizeFolderName(newName)
        if (cleanName.isBlank()) return
        val updated = getMultiRecents().map {
            if (it.id == id) it.copy(sessionName = cleanName, updatedAt = System.currentTimeMillis()) else it
        }
        persistMultiList(updated)
    }

    fun deleteMultiRecent(id: String) {
        persistMultiList(getMultiRecents().filterNot { it.id == id })
    }

    private fun persistMultiList(list: List<MultiRecentSession>) {
        val arr = JSONArray()
        list.forEach { session ->
            val linksArr = JSONArray()
            session.links.forEach { link ->
                linksArr.put(JSONObject().apply {
                    put("url", link.url)
                    put("health", link.health.name)
                    put("episodeCount", link.episodeCount)
                })
            }
            arr.put(JSONObject().apply {
                put("id", session.id)
                put("sessionName", session.sessionName)
                put("links", linksArr)
                put("completedEpisodes", session.completedEpisodes)
                put("totalEpisodes", session.totalEpisodes)
                put("updatedAt", session.updatedAt)
            })
        }
        prefs.edit().putString(KEY_MULTI_RECENT, arr.toString()).apply()
    }
}
