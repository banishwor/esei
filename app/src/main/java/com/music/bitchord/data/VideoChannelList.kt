package com.music.bitchord.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Where the Video tab's channel-seeded default shelves get
 * their official channels, so the list can change without an
 * app update (Bani's call, 26 Dec 2026).
 *
 * Three sources, in order: the last good remote list cached
 * on the device, refreshed at most daily from `channels.json`
 * in the Esei repo; and the bundled fallback — the same 65
 * verified channels compiled into [VideoFeed] — which stands
 * on first launch, offline, and whenever the remote file is
 * missing or fails strict validation. A bad file is ignored,
 * never partially applied: unknown shelf keys, a malformed
 * channel id, an oversized file or list, or a duplicate id
 * rejects the whole file and the previous list stands.
 *
 * Modular: this file plus one hook in
 * `MainViewModel.fetchVideo` is the whole slice. Refresh
 * never blocks the feed — [current] answers from cache or
 * bundled immediately and a due refresh runs behind it, so
 * a list edited on GitHub today stands from tomorrow's
 * first feed at the latest.
 */
object VideoChannelList {

    /** One shelf's seed channels, per default shelf. */
    data class Shelves(
        val manipuri: List<VideoFeed.DefaultChannel>,
        val hindi: List<VideoFeed.DefaultChannel>,
        val english: List<VideoFeed.DefaultChannel>,
    )

    /** The compiled-in fallback: the 65 verified channels. */
    val bundled = Shelves(
        manipuri = VideoFeed.MANIPURI_CHANNELS,
        hindi = VideoFeed.HINDI_CHANNELS,
        english = VideoFeed.ENGLISH_CHANNELS,
    )

    /**
     * The list to seed from right now: the cached remote list
     * when it still validates, else [bundled]. Kicks a
     * background refresh when one is due; never waits on the
     * network.
     */
    fun current(context: Context): Shelves {
        val prefs = prefs(context)
        val cached = prefs.getString(KEY_LIST, null)
        if (shouldRefresh(prefs.getLong(KEY_ATTEMPT_MS, 0L), System.currentTimeMillis())) {
            refreshAsync(context.applicationContext)
        }
        return resolve(cachedText = cached, remoteText = null)
    }

    /**
     * Which list stands: a valid remote answer over a valid
     * cache over the bundled fallback. Pure, so the offline
     * and bad-file rules are testable without a network.
     */
    fun resolve(cachedText: String?, remoteText: String?): Shelves =
        remoteText?.let(::parse) ?: cachedText?.let(::parse) ?: bundled

    /** Refresh at most daily; a first launch is always due. */
    fun shouldRefresh(lastAttemptMs: Long, nowMs: Long): Boolean =
        lastAttemptMs <= 0L || nowMs - lastAttemptMs >= REFRESH_INTERVAL_MS

    /**
     * Strict validation of a `channels.json` body, or null
     * when anything is off. The format is exactly three shelf
     * keys — `manipuri`, `hindi`, `english` — each a list of
     * `{"name": …, "id": "UC…"}` entries and nothing else:
     * extra keys, a blank or overlong name, a malformed or
     * duplicate id, an empty or overlong shelf, or an
     * oversized file all reject the whole file.
     */
    fun parse(text: String): Shelves? = runCatching { parseStrict(text) }.getOrNull()

    private fun parseStrict(text: String): Shelves? {
        if (text.length > MAX_FILE_CHARS) return null
        val root = runCatching { Json.parseToJsonElement(text) as? JsonObject }
            .getOrNull() ?: return null
        if (root.keys != SHELF_KEYS) return null
        val shelves = SHELF_KEYS.map { key ->
            val rows = root[key] as? JsonArray ?: return null
            if (rows.isEmpty() || rows.size > MAX_PER_SHELF) return null
            rows.map { row ->
                val entry = row as? JsonObject ?: return null
                if (entry.keys != ENTRY_KEYS) return null
                val name = entry["name"]?.jsonPrimitive?.contentOrNull?.trim()
                    ?.takeIf { it.isNotEmpty() && it.length <= MAX_NAME_CHARS }
                    ?: return null
                val id = entry["id"]?.jsonPrimitive?.contentOrNull
                    ?.takeIf { CHANNEL_ID.matches(it) }
                    ?: return null
                VideoFeed.DefaultChannel(name, id)
            }
        }
        val all = shelves.flatten()
        if (all.size > MAX_TOTAL) return null
        if (all.map { it.channelId }.distinct().size != all.size) return null
        return Shelves(shelves[0], shelves[1], shelves[2])
    }

    private fun refreshAsync(context: Context) {
        if (!refreshing.compareAndSet(false, true)) return
        scope.launch {
            try {
                val prefs = prefs(context)
                // Stamp the attempt first: a failing fetch is
                // retried tomorrow, not on every feed load.
                prefs.edit().putLong(KEY_ATTEMPT_MS, System.currentTimeMillis()).apply()
                val body = runCatching {
                    Http.client.newCall(Request.Builder().url(REMOTE_URL).build())
                        .execute().use { response ->
                            if (!response.isSuccessful) return@use null
                            val source = response.body?.source() ?: return@use null
                            // Buffer one byte past the cap so an
                            // oversized file is seen and rejected,
                            // never silently truncated into validity.
                            source.request(MAX_FILE_CHARS + 1L)
                            if (source.buffer.size > MAX_FILE_CHARS) null
                            else source.readUtf8()
                        }
                }.getOrNull()
                if (body != null && parse(body) != null) {
                    prefs.edit().putString(KEY_LIST, body).apply()
                }
            } finally {
                refreshing.set(false)
            }
        }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    /** Raw `channels.json` on the Esei repo's main branch. */
    const val REMOTE_URL =
        "https://raw.githubusercontent.com/banishwor/esei/main/channels.json"

    private const val PREF_NAME = "video_channel_list"
    private const val KEY_LIST = "last_good_list"
    private const val KEY_ATTEMPT_MS = "last_attempt_ms"
    private const val REFRESH_INTERVAL_MS = 24L * 60 * 60 * 1000
    private const val MAX_FILE_CHARS = 64 * 1024
    private const val MAX_PER_SHELF = 40
    private const val MAX_TOTAL = 120
    private const val MAX_NAME_CHARS = 80

    private val SHELF_KEYS = linkedSetOf("manipuri", "hindi", "english")
    private val ENTRY_KEYS = setOf("name", "id")
    private val CHANNEL_ID = Regex("UC[A-Za-z0-9_-]{22}")

    private val refreshing = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
}
