package com.sine.player.library

/** Keeps a scan or a lookup that partly failed from throwing away what the library already had. */
object ScanMerge {
    /** Sources whose folder URIs show which folder is inside which; servers and DLNA use bare ids. */
    private val pathSchemes = setOf("file", "smb", "webdav", "webdavs", "sftp", "nfs")

    /** Whether [uri] is [folder] or inside it ("Movies 2" isn't inside "Movies"). */
    fun isUnder(uri: String, folder: String): Boolean {
        val base = folder.trimEnd('/')
        return uri.trimEnd('/') == base || uri.startsWith("$base/")
    }

    private fun keeps(file: VideoFile, unreadable: Set<String>): Boolean = unreadable.any { folder ->
        val scheme = folder.substringBefore("://")
        if (scheme in pathSchemes) isUnder(file.folder, folder)
        // No telling what was below that folder, so keep everything from the same server.
        else file.folder.substringBefore("://") == scheme && authority(file.folder) == authority(folder)
    }

    private fun authority(uri: String) = uri.substringAfter("://").substringBefore('/').substringBefore('?')

    /** Movies from the last scan that live in folders this one couldn't read. */
    fun keptMovies(old: List<Movie>, unreadable: Set<String>): List<Movie> =
        if (unreadable.isEmpty()) emptyList() else old.filter { keeps(it.file, unreadable) }

    /** Shows from the last scan, cut down to the episodes in folders this one couldn't read. */
    fun keptShows(old: List<Show>, unreadable: Set<String>): List<Show> =
        if (unreadable.isEmpty()) emptyList()
        else old.mapNotNull { show ->
            show.episodes.filter { keeps(it.file, unreadable) }.takeIf { it.isNotEmpty() }?.let { show.copy(episodes = it) }
        }

    /** The same show in two roots (e.g. two drives) becomes one. */
    fun mergeShows(shows: List<Show>): List<Show> = shows.groupBy { it.key }.map { (_, group) ->
        group.first().copy(
            episodes = group.flatMap { it.episodes }.distinctBy { "${it.season}:${it.number}" }.sortedWith(compareBy({ it.season }, { it.number })),
            addedAt = group.maxOf { it.addedAt },
        )
    }

    /** What to save after a lookup that worked; [found] is null when TMDB has no match. */
    fun mergeMeta(existing: Meta?, found: Meta?, now: Long = System.currentTimeMillis()): Meta = when {
        found != null ->
            // A season that couldn't be fetched this time keeps its old episode details.
            if (existing?.tmdbId != null && existing.tmdbId == found.tmdbId) found.copy(episodes = existing.episodes + found.episodes) else found
        existing?.tmdbId != null ->
            existing.copy(fetchedAt = now, certificationKnown = true, collectionKnown = true, nextEpisodeKnown = true, creditsKnown = true)
        else -> Meta(null, null, null, null, null, null, emptyList(), null, fetchedAt = now)
    }
}
