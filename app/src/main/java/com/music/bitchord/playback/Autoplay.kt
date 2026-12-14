package com.music.bitchord.playback

import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.listentogether.ListenTogether
import com.music.bitchord.data.model.PlaybackSourceType
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.QueueTier
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.isEpisode
import com.music.bitchord.data.model.isSpokenWord
import com.music.bitchord.data.podcasts.EpisodeAutoplay
import com.music.bitchord.data.podcasts.KnownEpisodes
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.sources.TrackMatcher
import com.music.bitchord.playback.QueueCoordinator.asQueueEntry
import com.music.bitchord.ui.screens.ALBUM_SHELF_TITLES
import kotlinx.coroutines.CancellationException

/** Most AutoPlay-suggested tracks kept queued ahead of the current one at once. */
const val MAX_QUEUED_AUTOPLAY = 10

/**
 * While an album is playing, AutoPlay queues the artist's next album (the one after it on the
 * artist page, newest first) instead of radio suggestions. Set to false to get radio back.
 */
const val ALBUM_AUTOPLAY_ENABLED = true

/**
 * Whether AutoPlay is on for the music this device is playing.
 *
 * In a party it is the party's setting and not this phone's: AutoPlay is shared
 * there, so one member's preference cannot be what decides. [localPreference] is
 * `AppSettings.autoplay` and applies everywhere else.
 *
 * Shared by the playback service and by every surface that draws the toggle,
 * because they went their own ways once and the result was a button that lied:
 * the player read the local preference while the service obeyed the party's, so
 * a listener could sit under "AutoPlay on" getting no suggestions at all, press
 * it, and watch the label stay exactly as it was.
 */
fun autoplayEnabledFor(party: ListenTogether.State, localPreference: Boolean): Boolean =
    if (party.inParty) party.playback.autoplayEnabled else localPreference

/**
 * The one device in a party that tops the queue up, or null if there is none.
 *
 * Everybody runs this over the same membership and gets the same answer, which
 * is what stops five phones appending five different sets of suggestions to one
 * queue. The host supplies while it is connected; otherwise the lowest member id
 * takes over, chosen for being stable rather than for meaning anything.
 *
 * Except in a party locked to its host, where there is no stand-in. The server
 * refuses a `queueAdd` from a listener outright — `host_only`, whatever the
 * listener believes it is doing — so electing one produced a control that was
 * always refused, an error on that listener's phone and suggestions for nobody.
 * Returning null instead lets AutoPlay wait for the host, which is what the
 * party's own policy already says should happen.
 */
fun autoplaySupplierId(party: ListenTogether.State): String? {
    if (!party.inParty) return null
    val host = party.members.firstOrNull { it.isHost && it.connected }?.memberId
    if (party.hostOnlyControl) return host
    return host ?: party.members.asSequence()
        .filter { it.connected }
        .minByOrNull { it.memberId }
        ?.memberId
}

/**
 * Whether AutoPlay should forget its last seed and try the current track again.
 *
 * A completed load normally leaves its seed behind to de-duplicate the several
 * player callbacks caused by one queue edit. If that edit leaves the current
 * track with nothing after it, however, the seed is no longer useful: keeping
 * it would make an enabled AutoPlay queue stay empty forever.
 */
fun autoplayQueueNeedsRefresh(
    enabled: Boolean,
    repeatAll: Boolean,
    currentIndex: Int,
    itemCount: Int,
    loadInProgress: Boolean,
): Boolean = enabled &&
    !repeatAll &&
    !loadInProgress &&
    currentIndex >= 0 &&
    currentIndex == itemCount - 1

/**
 * Finds the YouTube id that should seed AutoPlay for a song. Module tracks do not
 * carry YouTube ids, so they are matched on YouTube before the radio request.
 */
suspend fun youtubeSeedFor(song: Song): String? {
    if (SourceRegistry.parseTrackKey(song.videoId) == null) return song.videoId
    val target = TrackMatcher.targetOf(song)
    val query = TrackMatcher.queries(target).firstOrNull() ?: return null
    return YtMusicRepository.search(query, SearchFilter.SONGS)
        .getOrNull()
        ?.filterIsInstance<SearchResult.Track>()
        ?.map { it.song }
        ?.let { TrackMatcher.best(it, target) }
        ?.videoId
}

/**
 * Loads, de-duplicates and resolves one AutoPlay batch. The playback service is
 * the only caller for the AutoPlay toggle; the player UI's explicit radio start
 * uses this same helper for its initial station batch.
 */
suspend fun loadAutoplayTracks(
    existing: List<Song>,
    seedSong: Song,
    limit: Int = MAX_QUEUED_AUTOPLAY,
): Result<List<Song>> {
    // Audiobooks play chapters strictly in order without suggestions.
    if (seedSong.isAudiobook) return Result.success(emptyList())
    // Podcast episodes only autoplay other podcast episodes (never music tracks).
    if (seedSong.isEpisode || KnownEpisodes.contains(seedSong.videoId)) {
        val nextEpisodes = EpisodeAutoplay.tracks(existing, seedSong, limit)
        KnownEpisodes.add(nextEpisodes.map { it.videoId })
        return Result.success(nextEpisodes.map {
            it.copy(
                playbackSource = seedSong.playbackSource ?: it.artist,
                playbackSourceType = seedSong.playbackSourceType,
                playbackSourceId = seedSong.playbackSourceId ?: it.episode?.showId,
            ).asQueueEntry(QueueTier.AUTOPLAY)
        })
    }
    // Playing an album: carry on with the artist's next album rather than a radio. A radio the
    // listener asked for (radioName set) is left alone, and so is the last album of an artist,
    // a single or a compilation: those fall through to the usual suggestions.
    if (ALBUM_AUTOPLAY_ENABLED && seedSong.radioName == null) {
        nextAlbumAutoplay(existing, seedSong)?.let { return Result.success(it) }
    }
    val seed = youtubeSeedFor(seedSong) ?: return Result.success(emptyList())
    val related = YtMusicRepository.radio(seed).getOrElse { return Result.failure(it) }
        .filterNot { it.isSpokenWord || KnownEpisodes.contains(it.videoId) }
    val extra = QueueBuilder.extend(existing, related, limit)
    if (extra.isEmpty()) return Result.success(emptyList())

    return Result.success(extra.map {
        it.copy(
            radioName = seedSong.radioName,
            playbackSource = seedSong.playbackSource,
            playbackSourceType = seedSong.playbackSourceType,
            playbackSourceId = seedSong.playbackSourceId,
        ).asQueueEntry(QueueTier.AUTOPLAY)
    })
}

// Small in-memory caches: AutoPlay is asked on every track change, and the artist's albums and
// the next album's tracks do not change from one track to the next.
private const val ALBUM_CACHE_SIZE = 16
private val artistAlbumsCache = object : LinkedHashMap<String, List<ShelfItem>>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<ShelfItem>>?) =
        size > ALBUM_CACHE_SIZE
}
private val albumTracksCache = object : LinkedHashMap<String, List<Song>>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Song>>?) =
        size > ALBUM_CACHE_SIZE
}

/**
 * The tracks of the album that follows the one [seedSong] is being played from, as AutoPlay
 * entries; an empty list when they are all queued already; null when AutoPlay should use its
 * radio instead (not an album, album not on the artist's Albums shelf, no later album, or a
 * network failure).
 */
private suspend fun nextAlbumAutoplay(existing: List<Song>, seedSong: Song): List<Song>? {
    // The queue was started from an album page: that is what the source id points at.
    val albumId = seedSong.playbackSourceId?.takeIf {
        seedSong.playbackSourceType == PlaybackSourceType.BROWSE && it.startsWith("MPREb")
    } ?: return null
    return try {
        val artistId = seedSong.artistId
            ?: seedSong.artists.firstOrNull { it.browseId != null }?.browseId
            ?: YtMusicRepository
                .findArtistPageId(seedSong.artists.firstOrNull()?.name ?: seedSong.artist)
                .getOrNull()
            ?: return null

        val albums = synchronized(artistAlbumsCache) { artistAlbumsCache[artistId] }
            ?: (YtMusicRepository.artistPage(artistId).getOrNull()
                ?.sections
                ?.firstOrNull { it.title.trim().lowercase() in ALBUM_SHELF_TITLES }
                ?.items
                ?: return null)
                .also { synchronized(artistAlbumsCache) { artistAlbumsCache[artistId] = it } }

        val index = albums.indexOfFirst { it.browseId == albumId }
        if (index < 0) return null
        val next = albums.getOrNull(index + 1) ?: return null
        val nextId = next.browseId ?: return null

        val tracks = synchronized(albumTracksCache) { albumTracksCache[nextId] }
            ?: (YtMusicRepository.browseSongs(nextId).getOrNull()?.songs?.takeIf { it.isNotEmpty() }
                ?: return null)
                .also { synchronized(albumTracksCache) { albumTracksCache[nextId] = it } }

        val taken = existing.mapTo(HashSet()) { it.videoId }
        tracks
            .filter { it.videoId !in taken && !it.isSpokenWord }
            .map { track ->
                track.copy(
                    thumbnailUrl = track.thumbnailUrl ?: next.thumbnailUrl,
                    albumId = track.albumId ?: nextId,
                    albumName = track.albumName ?: next.title,
                    artistId = track.artistId ?: artistId,
                    playbackSource = next.title,
                    playbackSourceType = PlaybackSourceType.BROWSE,
                    playbackSourceId = nextId,
                ).asQueueEntry(QueueTier.AUTOPLAY)
            }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }
}
