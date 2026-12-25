package com.sine.player.library

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class LibraryKind(val label: String) { MOVIES("Movies"), SHOWS("TV shows") }

data class LibraryRoot(val uri: String, val kind: LibraryKind)

data class VideoFile(val uri: String, val folder: String, val name: String, val size: Long, val modified: Long)

data class Movie(
    val key: String,
    val title: String,
    val year: Int?,
    val file: VideoFile,
    val localPoster: String?,
    val addedAt: Long,
)

data class Episode(val season: Int, val number: Int, val file: VideoFile)

data class Show(
    val key: String,
    val title: String,
    val year: Int?,
    val folder: String,
    val localPoster: String?,
    val episodes: List<Episode>,
    val addedAt: Long,
) {
    val seasons: List<Int> get() = episodes.map { it.season }.distinct().sorted()
}

/** [aired]: first air date as yyyy-MM-dd, when TMDB knows it. */
data class EpisodeMeta(val name: String?, val overview: String?, val still: String?, val aired: String? = null)

/** Episodes TMDB lists for a season you have part of, that have aired but aren't in the library. */
object MissingEpisodes {
    fun forSeason(meta: Map<String, EpisodeMeta>, season: Int, have: Set<Int>, today: String): List<Pair<Int, EpisodeMeta>> =
        meta.mapNotNull { (key, e) ->
            val (s, n) = key.split(':').let { it.getOrNull(0)?.toIntOrNull() to it.getOrNull(1)?.toIntOrNull() }
            if (s != season || n == null || n <= 0 || n in have) return@mapNotNull null
            // Unknown or future air dates aren't "missing" yet.
            val aired = e.aired ?: return@mapNotNull null
            if (aired > today) null else n to e
        }.sortedBy { it.first }
}

/** The next episode TMDB knows of for a show; [airDate] is yyyy-MM-dd. */
data class UpcomingEpisode(val season: Int, val number: Int, val airDate: String, val name: String?)

/** Shows in the library with an episode airing today or later, soonest first. */
object ComingUp {
    fun list(shows: List<Show>, meta: Map<String, Meta>, today: String): List<Pair<Show, UpcomingEpisode>> =
        shows.distinctBy { it.key }
            .mapNotNull { show -> meta[show.key]?.nextEpisode?.takeIf { it.airDate >= today }?.let { show to it } }
            .sortedWith(compareBy({ it.second.airDate }, { it.first.title }))
}

/** One film of a TMDB collection; [released] is yyyy-MM-dd when known. */
data class CollectionPart(val tmdbId: Int, val title: String, val released: String?, val poster: String?) {
    companion object {
        /** Parts that aren't among [owned] TMDB ids, in release order (unknown dates last). */
        fun missing(parts: List<CollectionPart>, owned: Set<Int>): List<CollectionPart> =
            parts.filter { it.tmdbId > 0 && it.tmdbId !in owned }.sortedBy { it.released ?: "9999" }
    }
}

/** A TMDB movie collection ("The Lord of the Rings Collection"). */
data class MovieCollection(val id: Int, val name: String, val poster: String?, val backdrop: String?)

/** Details from TMDB (or nothing, when there's no key or no match). */
data class Meta(
    val tmdbId: Int?,
    val title: String?,
    val overview: String?,
    val poster: String?,
    val backdrop: String?,
    val rating: Double?,
    val genres: List<String>,
    val year: Int?,
    val episodes: Map<String, EpisodeMeta> = emptyMap(),
    val fetchedAt: Long = System.currentTimeMillis(),
    val collection: MovieCollection? = null,
    /** Age rating as given (PG-13, TV-Y7, 12A, R-16…) for the TV's region, falling back to the US. */
    val certification: String? = null,
    /** False for details saved before ratings existed; those get looked up again. */
    val certificationKnown: Boolean = true,
    /** False for details saved before collections existed; those movies get looked up again. */
    val collectionKnown: Boolean = true,
    /** Shows only: TMDB's next_episode_to_air. */
    val nextEpisode: UpcomingEpisode? = null,
    /** False for details saved before the next episode was kept; those shows get looked up again. */
    val nextEpisodeKnown: Boolean = true,
    /** ISO 639-1 language the title was made in ("ja", "ko", "en"). */
    val originalLanguage: String? = null,
    /** Top-billed actors, and the director (or a show's creator). */
    val cast: List<String> = emptyList(),
    val director: String? = null,
    /** False for details saved before credits were kept; those get looked up again. */
    val creditsKnown: Boolean = true,
)

/** The library index: roots, what the last scan found, and cached metadata. Saved as JSON. */
class LibraryStore(private val file: File) {
    var roots by mutableStateOf<List<LibraryRoot>>(emptyList())
        private set
    var movies by mutableStateOf<List<Movie>>(emptyList())
        private set
    var shows by mutableStateOf<List<Show>>(emptyList())
        private set
    var meta by mutableStateOf<Map<String, Meta>>(emptyMap())
        private set
    var scannedAt by mutableStateOf(0L)
        private set

    init {
        load()
    }

    val isEmpty: Boolean get() = roots.isEmpty()

    @Synchronized
    fun addRoot(root: LibraryRoot) {
        roots = roots.filter { it.uri != root.uri } + root
        save()
    }

    @Synchronized
    fun removeRoot(uri: String) {
        roots = roots.filter { it.uri != uri }
        // A folder inside (or around) this one may still be in the library on its own.
        fun gone(folder: String) = ScanMerge.isUnder(folder, uri) && roots.none { ScanMerge.isUnder(folder, it.uri) }
        movies = movies.filter { !gone(it.file.folder) }
        shows = shows.mapNotNull { show ->
            show.copy(episodes = show.episodes.filter { !gone(it.file.folder) }).takeIf { it.episodes.isNotEmpty() }
        }
        save()
    }

    @Synchronized
    fun replaceContents(newMovies: List<Movie>, newShows: List<Show>) {
        // Keep the first-seen date so "recently added" survives rescans.
        val oldMovies = movies.associateBy { it.file.uri }
        val oldShows = shows.associateBy { it.key }
        movies = newMovies.map { m -> oldMovies[m.file.uri]?.let { m.copy(addedAt = it.addedAt) } ?: m }
        shows = newShows.map { s -> oldShows[s.key]?.let { old -> s.copy(addedAt = if (s.episodes.size > old.episodes.size) s.addedAt else old.addedAt) } ?: s }
        scannedAt = System.currentTimeMillis()
        save()
    }

    @Synchronized
    fun putMeta(key: String, value: Meta) {
        meta = meta + (key to value)
        save()
    }

    @Synchronized
    fun clearMeta() {
        meta = emptyMap()
        save()
    }

    fun movie(key: String) = movies.firstOrNull { it.key == key }
    fun show(key: String) = shows.firstOrNull { it.key == key }

    /** The library entry a file belongs to, for Trakt and the launcher row. */
    fun find(uri: String): Pair<Movie?, Pair<Show, Episode>?> {
        movies.firstOrNull { it.file.uri == uri }?.let { return it to null }
        shows.forEach { show -> show.episodes.firstOrNull { it.file.uri == uri }?.let { return null to (show to it) } }
        return null to null
    }

    @Synchronized
    private fun save() {
        val o = JSONObject()
            .put("roots", JSONArray().apply { roots.forEach { put(JSONObject().put("uri", it.uri).put("kind", it.kind.name)) } })
            .put("movies", JSONArray().apply { movies.forEach { put(encodeMovie(it)) } })
            .put("shows", JSONArray().apply { shows.forEach { put(encodeShow(it)) } })
            .put("meta", JSONObject().apply { meta.forEach { (k, v) -> put(k, encodeMeta(v)) } })
            .put("scannedAt", scannedAt)
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(file)
    }

    private fun load() {
        val o = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return
        roots = o.optJSONArray("roots").objects().mapNotNull { r ->
            val uri = r.optString("uri").ifEmpty { return@mapNotNull null }
            LibraryKind.entries.firstOrNull { it.name == r.optString("kind") }?.let { LibraryRoot(uri, it) }
        }
        movies = o.optJSONArray("movies").objects().mapNotNull { runCatching { decodeMovie(it) }.getOrNull() }
        shows = o.optJSONArray("shows").objects().mapNotNull { runCatching { decodeShow(it) }.getOrNull() }
        val m = o.optJSONObject("meta") ?: JSONObject()
        meta = m.keys().asSequence().mapNotNull { k -> runCatching { k to decodeMeta(m.getJSONObject(k)) }.getOrNull() }.toMap()
        scannedAt = o.optLong("scannedAt")
    }

    companion object {
        private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

        private fun encodeFile(f: VideoFile) = JSONObject().put("uri", f.uri).put("folder", f.folder).put("name", f.name).put("size", f.size).put("mod", f.modified)
        private fun decodeFile(o: JSONObject) = VideoFile(o.getString("uri"), o.getString("folder"), o.optString("name"), o.optLong("size"), o.optLong("mod"))

        fun encodeMovie(m: Movie): JSONObject = JSONObject().put("key", m.key).put("title", m.title).put("year", m.year ?: 0)
            .put("file", encodeFile(m.file)).put("poster", m.localPoster ?: "").put("added", m.addedAt)

        fun decodeMovie(o: JSONObject) = Movie(
            o.getString("key"), o.getString("title"), o.optInt("year").takeIf { it > 0 }, decodeFile(o.getJSONObject("file")),
            o.optString("poster").ifEmpty { null }, o.optLong("added"),
        )

        fun encodeShow(s: Show): JSONObject = JSONObject().put("key", s.key).put("title", s.title).put("year", s.year ?: 0)
            .put("folder", s.folder).put("poster", s.localPoster ?: "").put("added", s.addedAt)
            .put("episodes", JSONArray().apply { s.episodes.forEach { put(JSONObject().put("s", it.season).put("e", it.number).put("file", encodeFile(it.file))) } })

        fun decodeShow(o: JSONObject) = Show(
            o.getString("key"), o.getString("title"), o.optInt("year").takeIf { it > 0 }, o.getString("folder"),
            o.optString("poster").ifEmpty { null },
            o.optJSONArray("episodes").objects().map { Episode(it.getInt("s"), it.getInt("e"), decodeFile(it.getJSONObject("file"))) },
            o.optLong("added"),
        )

        fun encodeMeta(m: Meta): JSONObject = JSONObject().put("tmdb", m.tmdbId ?: 0).put("title", m.title ?: "").put("overview", m.overview ?: "")
            .put("poster", m.poster ?: "").put("backdrop", m.backdrop ?: "").put("rating", m.rating ?: 0.0)
            .put("genres", JSONArray(m.genres)).put("year", m.year ?: 0).put("at", m.fetchedAt)
            .put("cert", m.certification ?: "")
            .put("olang", m.originalLanguage ?: "")
            .put("cast", JSONArray(m.cast)).put("director", m.director ?: "")
            .put("next", m.nextEpisode?.let { JSONObject().put("s", it.season).put("e", it.number).put("date", it.airDate).put("name", it.name ?: "") } ?: JSONObject())
            .put("collection", m.collection?.let { JSONObject().put("id", it.id).put("name", it.name).put("poster", it.poster ?: "").put("backdrop", it.backdrop ?: "") } ?: JSONObject())
            .put("episodes", JSONObject().apply { m.episodes.forEach { (k, e) -> put(k, JSONObject().put("name", e.name ?: "").put("overview", e.overview ?: "").put("still", e.still ?: "").put("aired", e.aired ?: "")) } })

        fun decodeMeta(o: JSONObject): Meta {
            val eps = o.optJSONObject("episodes") ?: JSONObject()
            val genres = o.optJSONArray("genres") ?: JSONArray()
            return Meta(
                tmdbId = o.optInt("tmdb").takeIf { it > 0 },
                title = o.optString("title").ifEmpty { null },
                overview = o.optString("overview").ifEmpty { null },
                poster = o.optString("poster").ifEmpty { null },
                backdrop = o.optString("backdrop").ifEmpty { null },
                rating = o.optDouble("rating", 0.0).takeIf { it > 0 },
                genres = (0 until genres.length()).map { genres.getString(it) },
                year = o.optInt("year").takeIf { it > 0 },
                episodes = eps.keys().asSequence().associateWith { k ->
                    val e = eps.getJSONObject(k)
                    EpisodeMeta(
                        e.optString("name").ifEmpty { null },
                        e.optString("overview").ifEmpty { null },
                        e.optString("still").ifEmpty { null },
                        e.optString("aired").ifEmpty { null },
                    )
                },
                fetchedAt = o.optLong("at"),
                collection = o.optJSONObject("collection")?.takeIf { it.optInt("id") > 0 }?.let {
                    MovieCollection(it.getInt("id"), it.optString("name"), it.optString("poster").ifEmpty { null }, it.optString("backdrop").ifEmpty { null })
                },
                collectionKnown = o.has("collection"),
                certification = o.optString("cert").ifEmpty { null },
                certificationKnown = o.has("cert"),
                nextEpisodeKnown = o.has("next"),
                originalLanguage = o.optString("olang").ifEmpty { null },
                cast = o.optJSONArray("cast")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty(),
                director = o.optString("director").ifEmpty { null },
                creditsKnown = o.has("cast"),
                nextEpisode = o.optJSONObject("next")?.takeIf { it.optString("date").length == 10 }?.let {
                    UpcomingEpisode(it.optInt("s"), it.optInt("e"), it.getString("date"), it.optString("name").ifEmpty { null })
                },
            )
        }
    }
}
