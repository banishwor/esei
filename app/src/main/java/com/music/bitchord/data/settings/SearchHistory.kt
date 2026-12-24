package com.music.bitchord.data.settings

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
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

    // Unknown keys are ignored so a field added by a newer build does not
    // make the whole stored list unreadable to this one. (The reverse — an
    // older released build reading this build's list — is why tap counts
    // live in their own preference below, never in the history JSON.)
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(SearchHistoryEntity.serializer())
    private val addonSerializer = ListSerializer(String.serializer())
    private val countsSerializer = MapSerializer(String.serializer(), Int.serializer())
    private val videoMetaSerializer = MapSerializer(String.serializer(), VideoMeta.serializer())

    private val _recent = MutableStateFlow<List<SearchHistoryEntity>>(emptyList())

    /** Most recent first. */
    val recent: StateFlow<List<SearchHistoryEntity>> = _recent.asStateFlow()

    /**
     * Tap counts by lower-cased entity id, for most-searched ranking.
     *
     * Kept apart from [KEY_HISTORY] on purpose: that JSON's shape is what
     * released builds strict-decode on a backup restore, so a new field in
     * it would make their Recent Searches come back empty. A separate
     * preference is simply ignored by those builds. An id with no entry
     * here counts as 1 — being in the history means it was tapped at
     * least once — so ranking accumulates from the build that added
     * counts, with no invented history behind it.
     */
    private var counts: Map<String, Int> = emptyMap()

    /**
     * What the tapped row said about a track's type and length, by
     * lower-cased entity id, for the Video tab's personal shelf.
     *
     * A side preference for the same reason as [counts]: the history
     * JSON's shape must not change under released builds. An id with no
     * entry here is unknown — recorded before this was kept, or tapped
     * from a row that stated no type — and unknown is never presented
     * as a video.
     */
    private var videoMeta: Map<String, VideoMeta> = emptyMap()

    /** A tapped track row's stated type and duration. See [videoMeta]. */
    @Serializable
    internal data class VideoMeta(val isVideo: Boolean, val durationText: String? = null)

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
        // Pruned to the restored history: a backup from before counts
        // existed leaves every entry at the implicit 1, and counts for
        // entries the backup doesn't carry don't linger.
        counts = prunedCounts(
            runCatching {
                json.decodeFromString(countsSerializer, prefs.getString(KEY_COUNTS, null) ?: "{}")
            }.getOrDefault(emptyMap()),
            _recent.value,
        )
        videoMeta = prunedMeta(
            runCatching {
                json.decodeFromString(videoMetaSerializer, prefs.getString(KEY_VIDEO_META, null) ?: "{}")
            }.getOrDefault(emptyMap()),
            _recent.value,
        )
        _recent.value = _recent.value.map { withStoredMeta(it, videoMeta) }
        _addonRecent.value = runCatching {
            json.decodeFromString(addonSerializer, prefs.getString(KEY_ADDON_HISTORY, null) ?: "[]")
        }.getOrDefault(emptyList())
    }

    /**
     * Records [entity], or moves it back to the top if it's already there.
     * Matching is by id so re-tapping an existing entity updates its
     * timestamp and adds one to its tap count.
     */
    fun record(entity: SearchHistoryEntity) {
        val current = _recent.value
        // A re-tap whose row states no type must not erase what an
        // earlier tap established, and a confirmed video is not
        // downgraded by a later row that merely didn't say.
        val mergedMeta = mergedMeta(videoMeta[entity.id.lowercase()], entity)
        val effective = if (mergedMeta == null) entity else entity.copy(
            isVideo = mergedMeta.isVideo,
            durationText = mergedMeta.durationText,
        )
        val updated = recorded(current, effective)
        // An entry already in the history but with no stored count was
        // tapped once before counts existed, so its re-tap makes two.
        val base = counts[entity.id.lowercase()]
            ?: if (current.any { it.id.equals(entity.id, ignoreCase = true) }) 1 else 0
        val updatedCounts = prunedCounts(counts + (entity.id.lowercase() to base + 1), updated)
        val updatedMeta = prunedMeta(
            if (mergedMeta == null) videoMeta
            else videoMeta + (entity.id.lowercase() to mergedMeta),
            updated,
        )
        save(updated, updatedCounts, updatedMeta)
    }

    /**
     * [stored] updated by what [entity]'s tap stated, or [stored] alone
     * when the tap stated nothing. A confirmed video sticks: false can
     * mean a row that simply didn't say, true cannot. Duration takes
     * the newest stated value.
     */
    internal fun mergedMeta(stored: VideoMeta?, entity: SearchHistoryEntity): VideoMeta? {
        val stated = entity.isVideo ?: return stored
        return VideoMeta(
            isVideo = stated || stored?.isVideo == true,
            durationText = entity.durationText ?: stored?.durationText,
        )
    }

    /** [entity] with its stored type/duration reattached, if any. */
    internal fun withStoredMeta(
        entity: SearchHistoryEntity,
        meta: Map<String, VideoMeta>,
    ): SearchHistoryEntity {
        val stored = meta[entity.id.lowercase()] ?: return entity
        return entity.copy(isVideo = stored.isVideo, durationText = stored.durationText)
    }

    /** [meta] with only the ids still in [retained], as [prunedCounts]. */
    internal fun prunedMeta(
        meta: Map<String, VideoMeta>,
        retained: List<SearchHistoryEntity>,
    ): Map<String, VideoMeta> {
        val ids = retained.mapTo(HashSet()) { it.id.lowercase() }
        return meta.filterKeys { it in ids }
    }

    /** [current] with [entity] recorded at the top. */
    internal fun recorded(
        current: List<SearchHistoryEntity>,
        entity: SearchHistoryEntity,
    ): List<SearchHistoryEntity> {
        val deduped = current.filterNot { it.id.equals(entity.id, ignoreCase = true) }
        return (listOf(entity) + deduped).take(MAX_ENTRIES)
    }

    /** How many times [id] has been tapped; no stored count means once. */
    internal fun countOf(counts: Map<String, Int>, id: String): Int =
        counts[id.lowercase()] ?: 1

    /** [counts] with only the ids still in [retained] — eviction, remove and clear all prune through here. */
    internal fun prunedCounts(
        counts: Map<String, Int>,
        retained: List<SearchHistoryEntity>,
    ): Map<String, Int> {
        val ids = retained.mapTo(HashSet()) { it.id.lowercase() }
        return counts.filterKeys { it in ids }
    }

    /**
     * The [limit] most-searched entities, most tapped first; ties go to the
     * most recently tapped. Counts only accumulate from the build that
     * added them, so early on this is close to recency.
     */
    fun mostSearched(limit: Int = 5): List<SearchHistoryEntity> =
        mostSearched(_recent.value, counts, limit)

    internal fun mostSearched(
        current: List<SearchHistoryEntity>,
        counts: Map<String, Int>,
        limit: Int,
    ): List<SearchHistoryEntity> {
        if (limit <= 0) return emptyList()
        return current
            .sortedWith(
                compareByDescending<SearchHistoryEntity> { countOf(counts, it.id) }
                    .thenByDescending { it.timestamp },
            )
            .take(limit)
    }

    fun remove(id: String) {
        val updated = _recent.value.filterNot { it.id.equals(id, ignoreCase = true) }
        save(updated, prunedCounts(counts, updated), prunedMeta(videoMeta, updated))
    }

    fun clear() = save(emptyList(), emptyMap(), emptyMap())

    private fun save(
        value: List<SearchHistoryEntity>,
        updatedCounts: Map<String, Int>,
        updatedMeta: Map<String, VideoMeta>,
    ) {
        _recent.value = value
        counts = updatedCounts
        videoMeta = updatedMeta
        prefs.edit()
            .putString(KEY_HISTORY, json.encodeToString(serializer, value))
            .putString(KEY_COUNTS, json.encodeToString(countsSerializer, updatedCounts))
            .putString(KEY_VIDEO_META, json.encodeToString(videoMetaSerializer, updatedMeta))
            .apply()
    }

    private const val KEY_HISTORY = "search_history"
    private const val KEY_COUNTS = "search_history_counts"
    private const val KEY_VIDEO_META = "search_history_video_meta"
    private const val KEY_ADDON_HISTORY = "addon_search_history"
}
