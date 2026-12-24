package com.music.bitchord.data.settings

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import com.music.bitchord.data.model.SearchHistoryEntity
import com.music.bitchord.data.model.withCorrectedType

/**
 * What's been searched for lately, kept on this device only.
 *
 * YouTube Music has an account-level search history, but reading it back needs
 * a separate signed-in call on every keystroke's worth of empty query — and it
 * would be wrong for a signed-out user. A local list is instant, works either
 * way, and is what Spotify and Apple Music show in the same spot.
 *
 * Stored as JSON rather than a delimited string: a query can contain any
 * character, separators included.
 */
object SearchHistory {

    /** Deep enough to be useful, shallow enough that the list stays scannable. */
    private const val MAX_ENTRIES = 20

    private lateinit var prefs: SharedPreferences

    // Unknown keys are ignored so a field added by a newer build (count, for
    // one) does not make the whole stored list unreadable to an older one.
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(SearchHistoryEntity.serializer())
    private val addonSerializer = ListSerializer(String.serializer())

    private val _recent = MutableStateFlow<List<SearchHistoryEntity>>(emptyList())

    /** Most recent first. */
    val recent: StateFlow<List<SearchHistoryEntity>> = _recent.asStateFlow()

    private val _addonRecent = MutableStateFlow<List<String>>(emptyList())

    /**
     * What was typed into the Addons search, most recent first. Text only: an
     * addon search has no entity worth remembering, and re-running the words
     * is what a tap on it should do.
     */
    val addonRecent: StateFlow<List<String>> = _addonRecent.asStateFlow()

    fun recordAddonQuery(query: String) {
        val text = query.trim()
        if (text.isEmpty()) return
        saveAddon((listOf(text) + _addonRecent.value.filterNot { it.equals(text, ignoreCase = true) }).take(MAX_ENTRIES))
    }

    fun removeAddonQuery(query: String) = saveAddon(_addonRecent.value.filterNot { it == query })

    fun clearAddonQueries() = saveAddon(emptyList())

    private fun saveAddon(value: List<String>) {
        _addonRecent.value = value
        prefs.edit().putString(KEY_ADDON_HISTORY, json.encodeToString(addonSerializer, value)).apply()
    }

    fun init(context: Context) {
        prefs = context.getSharedPreferences("bitchord_settings", Context.MODE_PRIVATE)
        reload()
    }

    /**
     * Re-reads the list off disk.
     *
     * This shares its preference file with [AppSettings], so an import replaces
     * what is stored here without ever calling [record] — and the flow above
     * would otherwise go on serving the list the old device had.
     */
    fun reload() {
        if (!this::prefs.isInitialized) return
        _recent.value = runCatching {
            json.decodeFromString(serializer, prefs.getString(KEY_HISTORY, null) ?: "[]")
                .map { it.withCorrectedType() }
        }.getOrDefault(emptyList())
        _addonRecent.value = runCatching {
            json.decodeFromString(addonSerializer, prefs.getString(KEY_ADDON_HISTORY, null) ?: "[]")
        }.getOrDefault(emptyList())
    }

    /**
     * Records [entity], or moves it back to the top if it's already there.
     * Matching is by id so re-tapping an existing entity updates its timestamp
     * and adds one to its [SearchHistoryEntity.count].
     */
    fun record(entity: SearchHistoryEntity) {
        save(recorded(_recent.value, entity))
    }

    /** [current] with [entity] recorded at the top, its count carried over and bumped. */
    internal fun recorded(
        current: List<SearchHistoryEntity>,
        entity: SearchHistoryEntity,
    ): List<SearchHistoryEntity> {
        val existing = current.firstOrNull { it.id.equals(entity.id, ignoreCase = true) }
        val counted = entity.copy(
            count = if (existing != null) existing.count + 1 else entity.count.coerceAtLeast(1),
        )
        val deduped = current.filterNot { it.id.equals(entity.id, ignoreCase = true) }
        return (listOf(counted) + deduped).take(MAX_ENTRIES)
    }

    /**
     * The [limit] most-searched entities, most tapped first; ties go to the
     * most recently tapped. Counts only accumulate from the build that added
     * [SearchHistoryEntity.count], so early on this is close to recency.
     */
    fun mostSearched(limit: Int = 5): List<SearchHistoryEntity> =
        mostSearched(_recent.value, limit)

    internal fun mostSearched(
        current: List<SearchHistoryEntity>,
        limit: Int,
    ): List<SearchHistoryEntity> {
        if (limit <= 0) return emptyList()
        return current
            .sortedWith(
                compareByDescending<SearchHistoryEntity> { it.count }
                    .thenByDescending { it.timestamp },
            )
            .take(limit)
    }

    fun remove(id: String) {
        save(_recent.value.filterNot { it.id.equals(id, ignoreCase = true) })
    }

    fun clear() = save(emptyList())

    private fun save(value: List<SearchHistoryEntity>) {
        _recent.value = value
        prefs.edit().putString(KEY_HISTORY, json.encodeToString(serializer, value)).apply()
    }

    private const val KEY_HISTORY = "search_history"
    private const val KEY_ADDON_HISTORY = "addon_search_history"
}
