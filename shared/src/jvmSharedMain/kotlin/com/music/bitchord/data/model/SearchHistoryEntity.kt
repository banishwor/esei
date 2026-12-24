package com.music.bitchord.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/**
 * An entity the user tapped in search results — a track, album, artist, or playlist.
 *
 * Unlike raw query strings, these carry the exact identity (id, artwork, type) of what was
 * clicked, so recents render instantly with real cover art and tapping one navigates directly
 * to that entity instead of re-running a text search.
 */
@Serializable
data class SearchHistoryEntity(
    /** Unique id: videoId for tracks, browseId for albums/artists/playlists. */
    val id: String,
    /** Display title — song name, album name, artist name, etc. */
    val title: String,
    /** Subtitle — e.g. "Song • Drake", "Album • Artist", or just the type label. */
    val subtitle: String,
    /** Artwork URL for the cover/thumbnail. */
    val artworkUrl: String?,
    /** The kind of entity this represents. */
    val entityType: EntityType,
    /** Timestamp (epoch millis) — updated on each re-tap to bubble it to the top. */
    val timestamp: Long = System.currentTimeMillis(),
    /**
     * Whether the tapped row was a music-video upload rather than the
     * catalogue track, when the row said so. Null is unknown — every entry
     * recorded before this was kept, and any tap whose row carried no type.
     * Unknown is not a video: nothing may present it as one.
     *
     * Transient on purpose: the history JSON's shape is what released
     * builds strict-decode on a backup restore, so a new field in it would
     * empty their Recent Searches. This rides in a side preference instead
     * (see SearchHistory) and is reattached in memory.
     */
    @Transient val isVideo: Boolean? = null,
    /** The tapped row's stated duration, e.g. "3:30"; null when it said none. */
    @Transient val durationText: String? = null,
)

enum class EntityType {
    @SerialName("TRACK") TRACK,
    @SerialName("ALBUM") ALBUM,
    @SerialName("ARTIST") ARTIST,
    @SerialName("PLAYLIST") PLAYLIST,
    /** Any other page that opens rather than plays — a podcast show, for one. */
    @SerialName("OTHER") OTHER,
}

/**
 * This entry with its type put right, if an older build got it wrong.
 *
 * Those builds filed every page that wasn't an album, artist or playlist as a
 * TRACK, so a podcast show already in someone's history would go on trying to
 * play its browse id as a video.
 */
fun SearchHistoryEntity.withCorrectedType(): SearchHistoryEntity =
    if (entityType == EntityType.TRACK && id.startsWith("MPSPP")) copy(entityType = EntityType.OTHER) else this

/**
 * The track this entry plays, or null when it isn't one. A raw search term is
 * also stored as a TRACK (id "q:<term>") for backwards compatibility, and has
 * no video behind it.
 */
fun SearchHistoryEntity.toSong(): Song? = if (entityType == EntityType.TRACK && !id.startsWith("q:")) {
    Song(
        videoId = id,
        title = title,
        artist = subtitle,
        thumbnailUrl = artworkUrl,
        // Only a confirmed video is one; catalogue and unknown both read
        // false here, and the duration is whatever the tapped row stated.
        durationText = durationText,
        isVideo = isVideo == true,
    )
} else null
