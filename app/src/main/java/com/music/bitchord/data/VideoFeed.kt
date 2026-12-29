package com.music.bitchord.data

import com.music.bitchord.data.model.EntityType
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.SearchHistoryEntity
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.ShelfLayout
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.dedupedByVideoId
import com.music.bitchord.data.model.toSong

/**
 * Phase 1B: how the Video tab's shelves are assembled, and from what.
 *
 * Order is the product decision, so it lives in one pure function the
 * ordering test can pin: most-searched first, then the last five played,
 * then the channel-seeded default shelves (Manipuri, then Hindi and
 * English fill). Personal shelves come before the defaults so that when
 * [dedupedByVideoId] keeps one copy of an upload, the personal copy is
 * the one that wins.
 *
 * Native shelves only: a title, 16:9 cards, title and credit. No views,
 * dates, avatars or Shorts — nothing that would make this feel like a
 * browser inside the app.
 */
object VideoFeed {

    /** Which source a feed shelf came from, for cache/progressive swaps. */
    enum class ShelfKind {
        MOST_SEARCHED, RECENT, SUBSCRIPTIONS, MANIPURI, HINDI, ENGLISH,
    }

    /** A shelf with its source kind; [assemble] order is kind order. */
    data class KindedShelf(val kind: ShelfKind, val shelf: HomeShelf)

    /**
     * One official channel seeding a default shelf: the name as the
     * channel states it (the sanity check the fetch side reports
     * against — a fetched uploads page credited to a different name
     * drops that channel, never guesses a replacement) and its
     * channel id. Bani's order, 25-26 Dec 2026: search-seeded
     * defaults are rejected (unofficial/spam uploads); all three
     * defaults are official channels only, implement first and
     * add/remove from the told list later. Every id below was
     * verified before landing (65 channels: Manipuri 20, Hindi 19,
     * English 26; H360 PICTURES from Bani's supplied link).
     */
    data class DefaultChannel(val name: String, val channelId: String)

    val MANIPURI_CHANNELS = listOf(
        DefaultChannel("MAMI TAIBANG", "UCVzMjM4S_VyeUm2XqVvhGpQ"),
        DefaultChannel("SANDON RECORDS", "UCCOvRxshdh4YxUIwr8bjZEA"),
        DefaultChannel("Laishram Pictures", "UCGsoLLKeuaLegVfIsCxN_4g"),
        DefaultChannel("The BR Entertainment", "UCHjBmLoPsVECWk2M2fKzvBg"),
        DefaultChannel("YOUNG FILM PRODUCTION", "UCeqeLHhKI-23HzVGom4nAjA"),
        DefaultChannel("Sirius Films", "UCeP7LzT_PM6aei0yv-shh2w"),
        DefaultChannel("Epom Studios", "UC8CrSfF0Mo12swboUt4s-PQ"),
        DefaultChannel("Epom Media", "UCnP_0WRETLkxfZhepPTQbBw"),
        DefaultChannel("MFDC-Mobile Film Distribution Center", "UCSkJZcU5TP_tXDVrruAZy_Q"),
        DefaultChannel("THOUNA", "UC8YoUNQa5Vb1hbwHouJjsww"),
        DefaultChannel("GBDA Production House", "UCGIdc7YbUZawWFty2ElfUKQ"),
        DefaultChannel("Lanchenbi Leima", "UCDPZsr_9lTT7A5XmLavA1Aw"),
        DefaultChannel("KOHENSOME COLLECTION", "UCFMn7O4Ur_JZMepslngswAw"),
        DefaultChannel("Pushparani Huidrom", "UCuTbukc2DD90JLItnaSqVHA"),
        DefaultChannel("AJ Maisnam", "UC_9Xswmy4DVul27gYyGkK2g"),
        DefaultChannel("KHUMAN SALAI FILM PRODUCTION", "UC7q75Y60fsq4IsceCDtasQA"),
        DefaultChannel("LIKLAM FILM PRODUCTION", "UC2fJdqYAIhfQOi0IMctLDKg"),
        DefaultChannel("KR FILMS PRODUCTION", "UCAidrfS4wsWgDV_msVe_D7g"),
        DefaultChannel("Arbin Soibam", "UCXB84azuy16CWqJroyTztfA"),
        DefaultChannel("H360 PICTURES", "UCZnc7GjdVWPMFNmEDNu4MpA"),
    )

    val HINDI_CHANNELS = listOf(
        DefaultChannel("T-Series", "UCq-Fj5jknLsUf-MWSy4_brA"),
        DefaultChannel("Zee Music Company", "UCFFbwnve3yF62-tVXkTyHqg"),
        DefaultChannel("Sony Music India", "UC56gTxNs4f9xZ7Pa2i5xNzg"),
        DefaultChannel("Saregama Music", "UC_A7K2dXFsTMAciGmnNxy-Q"),
        DefaultChannel("Tips Official", "UCJrDMFOdv1I2k8n9oK_V21w"),
        DefaultChannel("Ishtar Music", "UCWi_65E_L8tQZ34C6wVAlpQ"),
        DefaultChannel("YRF", "UCbTLwN10NoCU4WDzLf1JMOA"),
        DefaultChannel("Dharma Productions", "UCKQKIY2YlI4L5QVg7hhfjrQ"),
        DefaultChannel("Warner Music India", "UC507uEmHkM4ZRoEYswIqMFQ"),
        DefaultChannel("Universal Music India", "UCye6Oz0mg46S362LwARGVcA"),
        DefaultChannel("Times Music", "UCo07fumrTn1w4AxcU4j_uDw"),
        DefaultChannel("Speed Records", "UCOsyDsO5tIt-VZ1iwjdQmew"),
        DefaultChannel("White Hill Music", "UCxQRUQmsAHA5GMAI4nddx_w"),
        DefaultChannel("Desi Music Factory", "UCLtNvbkqea8wN_kGtfgx_Mw"),
        DefaultChannel("Shemaroo Filmi Gaane", "UCP6uH_XlsxrXwZQ4DlqbqPg"),
        DefaultChannel("Ultra Bollywood", "UCmL1WlDI8UkXDXCXcBQN9CA"),
        DefaultChannel("Goldmines Gaane Sune Ansune", "UCtW7qWjpCZ8zps-Cf2NF26w"),
        DefaultChannel("Rajshri", "UCEKWXRsfUHkan-D_ljU8Asw"),
        DefaultChannel("Eros Universe", "UCX52tYZiEh_mHoFja3Veciw"),
    )

    val ENGLISH_CHANNELS = listOf(
        DefaultChannel("Taylor Swift", "UCqECaJ8Gagnn7YCbPEzWH6g"),
        DefaultChannel("Ed Sheeran", "UC0C-w0YjGpqDXGB8IHb662A"),
        DefaultChannel("Billie Eilish", "UCiGm_E4ZwYSHV3bcW1pnSeQ"),
        DefaultChannel("Ariana Grande", "UC9CoOnJkIBMdeijd9qYoT_g"),
        DefaultChannel("The Weeknd", "UC0WP5P-ufpRfjbNrmOWwLBQ"),
        DefaultChannel("Dua Lipa", "UC-J-KZfRV8c13fOCkhXdLiQ"),
        DefaultChannel("Bruno Mars", "UCoUM-UJ7rirJYP8CQ0EIaHA"),
        DefaultChannel("Justin Bieber", "UCIwFjwMjI0y7PDBVEO9-bkQ"),
        DefaultChannel("EminemMusic", "UCfM3zsQsOnfWNUppiycmBuw"),
        DefaultChannel("Adele", "UCsRM0YB_dabtEPGPTKo-gcw"),
        DefaultChannel("Coldplay", "UCDPM_n1atn2ijUwHd0NNRQw"),
        DefaultChannel("ImagineDragons", "UCT9zcQNlyht7fRlcjmflRSA"),
        DefaultChannel("Maroon 5", "UCBVjMGOIkavEAhyqpxJ73Dw"),
        DefaultChannel("Shawn Mendes", "UCAvCL8hyXjSUHKEGuUPr1BA"),
        DefaultChannel("Selena Gomez", "UCPNxhDvTcytIdvwXWAm43cA"),
        DefaultChannel("Camila Cabello", "UCio_FVgKVgqcHrRiXDpnqbw"),
        DefaultChannel("Post Malone", "UCeLHszkByNZtPKcaVXOCOQQ"),
        DefaultChannel("Drake", "UCByOQJjav0CUDwxCk-jVNRQ"),
        DefaultChannel("Rihanna", "UCcgqSM4YEo5vVQpqwN-MaNw"),
        DefaultChannel("Beyoncé", "UCuHzBCaKmtaLcRAOoazhCPA"),
        DefaultChannel("Lady Gaga", "UCNL1ZadSjHpjm4q9j2sVtOA"),
        DefaultChannel("Katy Perry", "UCYvmuw-JtVrTZQ-7Y4kd63Q"),
        DefaultChannel("OneRepublic", "UCi4EDAgjULwwNBHOg1aaCig"),
        DefaultChannel("Charlie Puth", "UCwppdrjsBPAZg5_cUwQjfMQ"),
        DefaultChannel("Alan Walker", "UCJrOtniJ0-NWz37R30urifQ"),
        DefaultChannel("Marshmello", "UCEdvpU2pFRCVqU6yIPyTpMQ"),
    )

    /**
     * The one search that still seeds anything: Manipuri keeps
     * [MANIPURI_SEARCH_EXTRAS] cards from a plain-YouTube
     * "Manipur Song" search (never YT Music — Video tab is full
     * YouTube) under the channel cards, deduped against them.
     * Hindi/English are channel-only, no search at all.
     */
    const val MANIPURI_EXTRAS_QUERY = "Manipur Song"

    /** Search-extra cards under the Manipuri channel cards. */
    const val MANIPURI_SEARCH_EXTRAS = 2

    /**
     * Personal cards (most-searched + listen-again) at or above
     * which the Hindi/English fill defaults drop. Below it they
     * fill the page; the Manipuri shelf stays either way.
     */
    const val PERSONAL_FILL_LIMIT = 10

    /** Cards on the subscriptions shelf. */
    const val SUBSCRIPTIONS_LIMIT = 20


    /**
     * Bani's cap for the default shelves: songs only, ten
     * minutes at most. This shelf alone carries the cap — the Video
     * tab's own search and the channel shelf keep every length.
     */
    const val DEFAULT_MAX_SECONDS = 10 * 60

    /** Cards per personal shelf; the last-played shelf is five by definition. */
    const val MOST_SEARCHED_LIMIT = 10
    const val RECENT_LIMIT = 5
    const val DEFAULT_LIMIT = 20

    /**
     * Recent plays to fetch before filtering: only confirmed videos stand
     * on the shelf, so fetching exactly [RECENT_LIMIT] would let a few
     * catalogue plays at the top shrink it below five for no reason.
     */
    const val RECENT_FETCH = 20


    /**
     * How many personal cards [assemble] would stand: the count
     * the fill-only rule reads, asked before fetching so a grown
     * feed never pays for Hindi/English searches it will drop.
     */
    fun personalCount(mostSearched: List<SearchHistoryEntity>, recent: List<Song>): Int {
        // Count cards that can actually stand: the same upload in
        // both personal shelves dedupes to one card in [assemble],
        // so counting it twice would drop the Hindi/English fill
        // while the personal shelves are still thin.
        val searched = confirmedVideos(
            mostSearched
                .filter { it.entityType == EntityType.TRACK && !it.id.startsWith("q:") }
                .mapNotNull { it.toSong() },
        ).distinctBy { it.videoId }.take(MOST_SEARCHED_LIMIT)
        val played = confirmedVideos(recent)
            .distinctBy { it.videoId }.take(RECENT_LIMIT)
        return (searched + played).distinctBy { it.videoId }.size
    }

    /** Whether the Hindi/English fill defaults stand for this feed. */
    fun fillDefaultsStand(mostSearched: List<SearchHistoryEntity>, recent: List<Song>): Boolean =
        personalCount(mostSearched, recent) < PERSONAL_FILL_LIMIT

    /**
     * The retained/cached base once local shelves are known: when
     * personal shelves are thick ([fill] false) the Hindi/English
     * fill shelves leave the base entirely. The same filtered
     * base must feed display and the cache snapshot — snapshotting
     * the unfiltered base would write Hindi/English back to disk
     * forever, flashing them on every cold start before local
     * shelves drop them again.
     */
    fun fillFilteredBase(
        base: List<KindedShelf>,
        fill: Boolean,
    ): List<KindedShelf> = if (fill) {
        base
    } else {
        base.filter { kinded ->
            kinded.kind != ShelfKind.HINDI && kinded.kind != ShelfKind.ENGLISH
        }
    }

    /**
     * One mixed subscriptions row from each subscribed channel's
     * uploads, newest first per channel (the order the uploads
     * playlist answers in). No date rides on a [Song], so across
     * channels the merge is round-robin by rank: every channel's
     * newest, then every channel's next — no channel floods the
     * row and the freshest upload of each stands first. Video
     * rows only, Shorts out, repeats keep their first copy. No
     * ten-minute cap: these are channels the user chose.
     */
    fun subscriptionSongs(channels: List<List<Song>>): List<Song> =
        roundRobin(channels, SUBSCRIPTIONS_LIMIT, ::playableVideos)

    /**
     * One channel-seeded default shelf from each official
     * channel's uploads, newest first per channel. Same
     * round-robin-by-rank merge as subscriptions — a [Song]
     * carries no upload date, so this is rank order, never a
     * claimed newest-first across channels, which is why the
     * shelf titles dropped "New". Unlike subscriptions the
     * default rules apply per channel before ranking: stated
     * length over a minute and at most [DEFAULT_MAX_SECONDS],
     * missing duration drops (the Shorts/compilation guard
     * cannot be verified without it), so a channel whose newest
     * upload is a Short or a compilation contributes its newest
     * song instead of wasting its rank.
     */
    fun channelSeededSongs(
        channels: List<List<Song>>,
        limit: Int = DEFAULT_LIMIT,
    ): List<Song> = roundRobin(channels, limit, ::defaultVideos)

    /**
     * The Manipuri shelf: channel cards first, then up to
     * [MANIPURI_SEARCH_EXTRAS] plain-YouTube search extras under
     * them. An extra already standing as a channel card is
     * skipped for the next extra (dedupe-next), never shown
     * twice; extras obey the same 1-10 minute stated-length
     * rules. Channel cards leave exactly the extras' room —
     * and backfill it when fewer extras stand, so Manipuri
     * stays the longest default either way.
     */
    fun manipuriSongs(channels: List<List<Song>>, searchExtras: List<Song>): List<Song> {
        val channelSongs = channelSeededSongs(channels)
        val head = channelSongs.take(DEFAULT_LIMIT - MANIPURI_SEARCH_EXTRAS)
        val standing = head.map { it.videoId }.toSet()
        val extras = defaultVideos(searchExtras)
            .distinctBy { it.videoId }
            .filter { it.videoId !in standing }
            .take(MANIPURI_SEARCH_EXTRAS)
        val backfill = channelSongs.drop(head.size)
            .filter { song -> extras.none { it.videoId == song.videoId } }
        return (head + extras + backfill).take(DEFAULT_LIMIT)
    }

    private fun roundRobin(
        channels: List<List<Song>>,
        limit: Int,
        filter: (List<Song>) -> List<Song>,
    ): List<Song> {
        val perChannel = channels.map { filter(it).distinctBy { song -> song.videoId } }
        val out = mutableListOf<Song>()
        val standing = mutableSetOf<String>()
        var rank = 0
        while (out.size < limit) {
            var added = false
            for (uploads in perChannel) {
                val song = uploads.getOrNull(rank) ?: continue
                // The same upload on two channels keeps its first
                // copy and must not spend a second slot: dedupe
                // before the cap, so later ranks backfill the
                // shelf to its limit instead of shrinking it.
                if (!standing.add(song.videoId)) continue
                out += song
                added = true
                if (out.size >= limit) break
            }
            if (!added && perChannel.all { rank >= it.size }) break
            rank++
        }
        return out
    }



    /**
     * The feed, in order. Any source may be empty — a fresh install has
     * no searches and no plays, and still gets the default shelf.
     *
     * [mostSearched] is the raw ranking (all entity types); only TRACK
     * entries with a real video behind them belong here, so albums,
     * artists and raw `q:` terms are filtered at this assembly site.
     * Personal rows are reconstructions, so they stand only when their
     * stored metadata confirms a video of known, non-Short length — a
     * catalogue track, an entry recorded before type/duration were kept,
     * and a confirmed video of unknown length are all left off rather
     * than presented as videos. Ranking among the confirmed is the
     * personal ranking, untouched. [recent] is last-played, newest
     * first. [manipuriChannels] / [hindiChannels] / [englishChannels]
     * are one uploads list per official channel (see
     * [MANIPURI_CHANNELS] and friends), merged round-robin by rank
     * by [channelSeededSongs]; [manipuriExtras] is the plain-YouTube
     * search answer Manipuri alone still takes extras from. Default
     * shelves keep songs only — stated length over a minute and at
     * most [DEFAULT_MAX_SECONDS] — so long compilations and
     * full-programme uploads stay off them. The cap is the defaults'
     * alone: personal shelves keep what the user actually searched
     * and played, at any length.
     */
    fun assemble(
        mostSearched: List<SearchHistoryEntity>,
        recent: List<Song>,
        manipuriChannels: List<List<Song>>,
        mostSearchedTitle: String,
        recentTitle: String,
        defaultTitle: String,
        subscriptions: List<List<Song>> = emptyList(),
        subscriptionsTitle: String = "",
        manipuriExtras: List<Song> = emptyList(),
        hindiChannels: List<List<Song>> = emptyList(),
        hindiTitle: String = "",
        englishChannels: List<List<Song>> = emptyList(),
        englishTitle: String = "",
    ): List<HomeShelf> = assembleKinded(
        mostSearched, recent, manipuriChannels, mostSearchedTitle,
        recentTitle, defaultTitle, subscriptions, subscriptionsTitle,
        manipuriExtras, hindiChannels, hindiTitle, englishChannels,
        englishTitle,
    ).map { it.shelf }

    /**
     * [assemble] with each shelf's source kind kept.
     *
     * Display assembly dedupes across shelves by default, so a
     * personal copy wins. The progressive feed asks for the raw
     * shelves instead and dedupes only at display merge: public
     * metadata eligibility for the disk cache must not depend on
     * transient history shelves, or clearing Recent could lose a
     * public card that was merely hidden behind the Recent copy.
     */
    fun assembleKinded(
        mostSearched: List<SearchHistoryEntity>,
        recent: List<Song>,
        manipuriChannels: List<List<Song>>,
        mostSearchedTitle: String,
        recentTitle: String,
        defaultTitle: String,
        subscriptions: List<List<Song>> = emptyList(),
        subscriptionsTitle: String = "",
        manipuriExtras: List<Song> = emptyList(),
        hindiChannels: List<List<Song>> = emptyList(),
        hindiTitle: String = "",
        englishChannels: List<List<Song>> = emptyList(),
        englishTitle: String = "",
        dedupeAcrossShelves: Boolean = true,
    ): List<KindedShelf> {
        // Fill-only: Hindi/English stand only while the personal
        // shelves are thin. Manipuri stands regardless, first
        // among the defaults and longest.
        val fill = fillDefaultsStand(mostSearched, recent)
        val shelves = listOfNotNull(
            shelf(
                mostSearchedTitle,
                confirmedVideos(
                    mostSearched
                        .filter { it.entityType == EntityType.TRACK && !it.id.startsWith("q:") }
                        .mapNotNull { it.toSong() },
                ),
                MOST_SEARCHED_LIMIT,
            )?.let { KindedShelf(ShelfKind.MOST_SEARCHED, it) },
            shelf(recentTitle, confirmedVideos(recent), RECENT_LIMIT)
                ?.let { KindedShelf(ShelfKind.RECENT, it) },
            // The user's own channels, above every default shelf.
            if (subscriptionsTitle.isBlank()) null
            else shelf(subscriptionsTitle, subscriptionSongs(subscriptions), SUBSCRIPTIONS_LIMIT)
                ?.let { KindedShelf(ShelfKind.SUBSCRIPTIONS, it) },
            shelf(defaultTitle, manipuriSongs(manipuriChannels, manipuriExtras), DEFAULT_LIMIT)
                ?.let { KindedShelf(ShelfKind.MANIPURI, it) },
            if (!fill || hindiTitle.isBlank()) null
            else shelf(hindiTitle, channelSeededSongs(hindiChannels), DEFAULT_LIMIT)
                ?.let { KindedShelf(ShelfKind.HINDI, it) },
            if (!fill || englishTitle.isBlank()) null
            else shelf(englishTitle, channelSeededSongs(englishChannels), DEFAULT_LIMIT)
                ?.let { KindedShelf(ShelfKind.ENGLISH, it) },
        )
        return if (dedupeAcrossShelves) dedupeKinded(shelves) else shelves
    }

    /**
     * Progressive merge: [fresh] shelves replace same-kind shelves
     * in [base] (the disk-cached feed), kinds not yet landed keep
     * their cached shelf, and the result stands in canonical kind
     * order deduped by video id — personal copies win, as in
     * [assembleKinded]. A fresh source that landed empty produces
     * no shelf, so its cached shelf stands (quiet refresh: a
     * failed source never blanks a shelf already on screen).
     */
    fun mergeKinded(
        base: List<KindedShelf>,
        fresh: List<KindedShelf>,
    ): List<KindedShelf> = dedupeKinded(mergeKindedUndeduped(base, fresh))

    /**
     * Same-kind replacement in canonical order, without deduping
     * across shelves. This is the metadata/presentation form:
     * display dedupe is applied separately by [mergeKinded], so
     * a card hidden behind a personal or subscriptions copy is
     * still present if that copy later clears or leaves.
     */
    fun mergeKindedUndeduped(
        base: List<KindedShelf>,
        fresh: List<KindedShelf>,
    ): List<KindedShelf> {
        val byKind = LinkedHashMap<ShelfKind, HomeShelf>()
        base.forEach { byKind[it.kind] = it.shelf }
        fresh.forEach { byKind[it.kind] = it.shelf }
        return ShelfKind.entries.mapNotNull { kind ->
            byKind[kind]?.let { KindedShelf(kind, it) }
        }
    }

    /**
     * The public/subscriptions part of the feed presently on
     * screen that may stand as a refresh base for [identity].
     * History-derived shelves never carry over — they are
     * re-derived from current local records, so cleared history
     * stays cleared — and subscriptions carry only for the exact
     * identity they were shown to. Public shelves may stand for
     * anyone. This is what keeps a failed pull-refresh from
     * blanking good visible cards when the disk cache is absent
     * or older than the screen.
     */
    fun retainedVisible(
        visible: List<KindedShelf>,
        visibleIdentity: String?,
        identity: String?,
    ): List<KindedShelf> = visible.filter { kinded ->
        when (kinded.kind) {
            ShelfKind.MOST_SEARCHED, ShelfKind.RECENT -> false
            ShelfKind.SUBSCRIPTIONS ->
                visibleIdentity != null && visibleIdentity == identity
            ShelfKind.MANIPURI, ShelfKind.HINDI, ShelfKind.ENGLISH -> true
        }
    }

    /**
     * Base shelves for a fetch: disk cache underneath, retained
     * visible shelves winning same-kind replacement. A refresh
     * therefore never regresses to older disk state, and a feed
     * already on screen survives an absent/evicted cache file.
     */
    fun presentationBase(
        cached: List<KindedShelf>,
        visible: List<KindedShelf>,
        visibleIdentity: String?,
        identity: String?,
    ): List<KindedShelf> = mergeKindedUndeduped(
        cached.filter {
            it.kind != ShelfKind.MOST_SEARCHED && it.kind != ShelfKind.RECENT
        },
        retainedVisible(visible, visibleIdentity, identity),
    )

    /**
     * The snapshot eligible for the disk cache: cacheable kinds
     * only, same-kind fresh replacement, and no dedupe against
     * history-derived (or any other) shelves. Display dedupe
     * must never decide which public metadata survives.
     */
    fun cacheSnapshot(
        base: List<KindedShelf>,
        fresh: List<KindedShelf>,
        removeSubscriptions: Boolean = false,
    ): List<KindedShelf> = mergeKindedUndeduped(base, fresh).filter { kinded ->
        kinded.kind != ShelfKind.MOST_SEARCHED &&
            kinded.kind != ShelfKind.RECENT &&
            !(removeSubscriptions && kinded.kind == ShelfKind.SUBSCRIPTIONS)
    }

    /**
     * Whether a partially-landed Manipuri shelf is worth showing
     * on a first launch (no cached shelf to keep): a few channels
     * in and enough cards to read as a shelf, or complete. Before
     * that the spinner is honester than a one-channel shelf that
     * reorders under the reader's thumb.
     */
    fun shouldPublishPartial(landedChannels: Int, totalChannels: Int, cards: Int): Boolean =
        cards > 0 && (landedChannels >= totalChannels ||
            (landedChannels >= PARTIAL_MIN_CHANNELS && cards >= PARTIAL_MIN_CARDS))

    private const val PARTIAL_MIN_CHANNELS = 3
    private const val PARTIAL_MIN_CARDS = 6

    private fun dedupeKinded(shelves: List<KindedShelf>): List<KindedShelf> {
        val seen = HashSet<String>()
        return shelves.mapNotNull { kinded ->
            val items = kinded.shelf.items.filter {
                it.videoId?.let(seen::add) == true
            }
            if (items.isEmpty()) null
            else kinded.copy(shelf = kinded.shelf.copy(items = items))
        }
    }

    /**
     * The watch page's queue: every feed card in shelf order, with one
     * polish reordering — after the tapped card, uploads from the same
     * channel/artist come first (stable within each group), so Up next
     * and AutoPlay continue with the channel the viewer chose before
     * the rest of the feed. Cards before the tapped one keep feed
     * order, so Previous still walks back through what the feed
     * showed. Cards are already deduped across shelves by [assemble];
     * the tapped card's index is where playback starts. Null when the
     * card is not in the feed.
     */
    fun watchQueue(shelves: List<HomeShelf>, tappedVideoId: String): Pair<List<Song>, Int>? {
        val songs = shelves.flatMap { shelf ->
            shelf.items.mapNotNull { item ->
                item.videoId?.let { videoId ->
                    Song(
                        videoId = videoId,
                        title = item.title,
                        artist = item.subtitle,
                        thumbnailUrl = item.thumbnailUrl,
                        durationText = item.durationText,
                        // Stats ride through to the Up-next rows;
                        // without this the queue rows stated none
                        // even where the feed card had them.
                        viewCountText = item.viewCountText,
                        publishedText = item.publishedText,
                        // The card's own type, never assumed: a row the
                        // feed could not confirm as a video must not
                        // become one by being queued from here.
                        isVideo = item.isVideo,
                        // Phase 1D: seed and every Up-next row carry
                        // the Video origin, so AutoSave can refuse
                        // them however playback reaches them. The
                        // QueueSource at the tap site stamps the
                        // same type (plus shelf title) over this.
                        playbackSourceType = PlaybackSourceType.VIDEO,
                    )
                }
            }
        }
        val index = songs.indexOfFirst { it.videoId == tappedVideoId }
        if (index < 0) return null
        // Same channel first after the tapped card. The queue itself
        // is reordered, not just the list on screen, so the Up-next
        // rows, their tap targets and AutoPlay's next track all agree.
        // A blank credit matches nothing — unknown channels must not
        // cluster at the top as if they were one channel.
        val channel = channelKey(songs[index].artist)
        if (channel.isEmpty()) return songs to index
        val after = songs.drop(index + 1)
        val (sameChannel, rest) = after.partition { channelKey(it.artist) == channel }
        if (sameChannel.isEmpty()) return songs to index
        return (songs.take(index + 1) + sameChannel + rest) to index
    }

    /** Cards on the channel-tap shelf; a shelf, not a channel page. */
    const val CHANNEL_SHELF_LIMIT = 10

    /**
     * The channel a credit names, as a person reads it: any " • …"
     * tail (views, date) and YouTube's auto-generated " - Topic"
     * suffix dropped, case kept. Blank when the credit names nobody.
     * This is both the shelf's heading name and its search query —
     * shelf cards carry no channel id, so the name is the identity
     * the Video tab has, exactly as same-channel Up-next grouping
     * already treats it.
     */
    fun channelName(artist: String): String {
        val name = artist.substringBefore(" •").trim()
        return if (name.endsWith(" - Topic", ignoreCase = true)) {
            name.dropLast(" - Topic".length).trim()
        } else {
            name
        }
    }

    /**
     * The channel-tap shelf: from a plain youtube.com search for the channel's
     * name, only rows credited to that same channel — a search for a
     * singer also answers with other channels' uploads of her songs,
     * and those are not "more from this channel". Shorts, non-videos
     * and podcasts drop as everywhere on the Video tab, the video
     * already playing is left out, repeats keep their first copy,
     * and every row carries the Video origin so playing from here
     * never auto-saves. A blank credit shelves nothing.
     */
    fun sameChannelShelf(
        artist: String,
        results: List<Song>,
        currentVideoId: String?,
        limit: Int = CHANNEL_SHELF_LIMIT,
    ): List<Song> {
        val channel = channelKey(artist)
        if (channel.isEmpty()) return emptyList()
        return playableVideos(results)
            .filter { channelKey(it.artist) == channel && it.videoId != currentVideoId }
            .distinctBy { it.videoId }
            .take(limit)
            .map { it.copy(playbackSourceType = PlaybackSourceType.VIDEO) }
    }

    /** Rows on the Video tab's own search page; one page of results. */
    const val SEARCH_LIMIT = 30

    /**
     * The Video tab's own search results, from a Videos-filter search:
     * strictly video rows — an audio-only row the backend slipped in
     * drops rather than opening a watch page with nothing to watch —
     * no Shorts or podcasts, repeats keep their first copy, and every
     * row carries the Video origin, so playing from here never
     * auto-saves and never banks listening, exactly as from the feed.
     * Searching here records nothing: the music search history and
     * its counts are the main Search tab's, untouched by this page.
     */
    fun searchResults(results: List<Song>, limit: Int = SEARCH_LIMIT): List<Song> =
        playableVideos(results)
            .distinctBy { it.videoId }
            .take(limit)
            .map { it.copy(playbackSourceType = PlaybackSourceType.VIDEO) }

    /**
     * The channel a credit names, for same-channel grouping: case and
     * spacing folded, YouTube's auto-generated " - Topic" suffix and
     * any " • …" tail (views, date) dropped, so "Sana - Topic" and
     * "sana" group together.
     */
    private fun channelKey(artist: String): String =
        channelName(artist).lowercase()

    private fun shelf(title: String, songs: List<Song>, limit: Int): HomeShelf? {
        val items = songs.filter(::isPlayableHere).distinctBy { it.videoId }
            .take(limit).map { song ->
            ShelfItem(
                title = song.title,
                // Channel on its own line, stats beside it in their
                // own fields: packed into one "Channel • views • ago"
                // line, a long channel name truncated the age away
                // on Bani's phone. The card draws stats on line two.
                subtitle = song.artist,
                viewCountText = song.viewCountText?.takeIf { it.isNotBlank() },
                publishedText = song.publishedText?.takeIf { it.isNotBlank() },
                thumbnailUrl = song.thumbnailUrl,
                videoId = song.videoId,
                browseId = null,
                // The row's own type, never assumed: every shelf here is
                // filtered to confirmed videos before this point, and a
                // card must not claim more than its source knew.
                isVideo = song.isVideo,
                durationText = song.durationText,
            )
        }
        return if (items.isEmpty()) null
        else HomeShelf(title = title, items = items, layout = ShelfLayout.VIDEO)
    }

    /** Seed-search rows that belong on the feed: video uploads, no Shorts. */
    private fun playableVideos(songs: List<Song>): List<Song> =
        songs.filter { it.isVideo && isPlayableHere(it) }

    /**
     * Default-shelf rows: playable videos of stated, song length —
     * at most [DEFAULT_MAX_SECONDS]. A row stating no duration
     * drops here even though [playableVideos] keeps it elsewhere:
     * with no stated length there is no way to know it is a song
     * and not the hour-long compilation the cap exists to keep
     * off this shelf.
     */
    private fun defaultVideos(songs: List<Song>): List<Song> =
        playableVideos(songs).filter { song ->
            durationSeconds(song.durationText)?.let { it <= DEFAULT_MAX_SECONDS } ?: false
        }

    /**
     * Personal rows that belong on the feed: confirmed video uploads of
     * known length over a minute. Stricter than [playableVideos] on
     * duration because these rows are rebuilt from stored history — a
     * lost duration there is exactly how a Short would slip through,
     * where a live Videos-filter search row that states no duration is
     * still a stated video.
     */
    private fun confirmedVideos(songs: List<Song>): List<Song> =
        songs.filter { it.isVideo && isPlayableHere(it, requireKnownDuration = true) }

    /**
     * A row the Video tab can actually play: a YouTube id (not a local
     * file or a peer's `content://` row, which recent plays can carry),
     * not a podcast, and not a Short — a known duration of a minute or
     * less. Unknown duration is kept only where the caller allows it
     * (the live seed search); personal rows must state theirs.
     */
    private fun isPlayableHere(song: Song, requireKnownDuration: Boolean = false): Boolean {
        if (song.isPodcast) return false
        if (song.localUri != null || "://" in song.videoId) return false
        val seconds = durationSeconds(song.durationText)
        return if (seconds == null) !requireKnownDuration else seconds > 60
    }

    private fun durationSeconds(text: String?): Int? {
        val parts = text?.trim()?.split(":")?.map { it.toIntOrNull() ?: return null }
            ?: return null
        if (parts.isEmpty() || parts.size > 3) return null
        return parts.fold(0) { total, part -> total * 60 + part }
    }
}
