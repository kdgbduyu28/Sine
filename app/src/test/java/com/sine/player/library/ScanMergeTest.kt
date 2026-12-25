package com.sine.player.library

import com.sine.player.data.PlaybackRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ScanMergeTest {
    private fun file(folder: String, name: String) = VideoFile("$folder/$name", folder, name, 1, 1)
    private fun movie(folder: String, name: String) = Movie(name, name, null, file(folder, name), null, 1)
    private fun show(key: String, vararg episodes: Episode) = Show(key, key, null, episodes.first().file.folder, null, episodes.toList(), 1)
    private fun record(uri: String, position: Long, at: Long) = PlaybackRecord(uri, uri, null, position, 1_000_000, at)

    @Test
    fun `folder prefixes stop at a slash`() {
        assertTrue(ScanMerge.isUnder("smb://nas/Movies/Dune", "smb://nas/Movies/"))
        assertTrue(ScanMerge.isUnder("smb://nas/Movies", "smb://nas/Movies/"))
        assertFalse(ScanMerge.isUnder("smb://nas/Movies%202/Dune", "smb://nas/Movies"))
        assertFalse(ScanMerge.isUnder("smb://nas/Movies2", "smb://nas/Movies"))
    }

    @Test
    fun `movies in folders that couldn't be read are kept`() {
        val old = listOf(movie("smb://nas/Movies/A", "a.mkv"), movie("file:///storage/USB/B", "b.mkv"))
        assertEquals(emptyList<Movie>(), ScanMerge.keptMovies(old, emptySet()))
        assertEquals(listOf("a.mkv"), ScanMerge.keptMovies(old, setOf("smb://nas/Movies")).map { it.key })
        assertEquals(emptyList<Movie>(), ScanMerge.keptMovies(old, setOf("smb://nas/TV")))
    }

    @Test
    fun `a media server's folders don't nest, so all of that server is kept`() {
        val old = listOf(movie("jellyfin://one/folder9", "a"), movie("jellyfin://two/folder9", "b"))
        assertEquals(listOf("a"), ScanMerge.keptMovies(old, setOf("jellyfin://one/library1?title=Movies")).map { it.key })
    }

    @Test
    fun `an unreadable season joins the seasons that were scanned`() {
        val s1 = Episode(1, 1, file("smb://nas/TV/Bluey/Season 1", "1.mkv"))
        val s2 = Episode(2, 1, file("smb://nas/TV/Bluey/Season 2", "1.mkv"))
        val kept = ScanMerge.keptShows(listOf(show("bluey", s1, s2)), setOf("smb://nas/TV/Bluey/Season 2"))
        assertEquals(listOf(s2), kept.single().episodes)
        assertEquals(listOf(s1, s2), ScanMerge.mergeShows(listOf(show("bluey", s1)) + kept).single().episodes)
    }

    @Test
    fun `no match doesn't blank details, and seasons that weren't fetched stay`() {
        val old = Meta(5, "Bluey", null, "p", null, null, emptyList(), null, mapOf("1:1" to EpisodeMeta("One", null, null)), fetchedAt = 1)
        val none = ScanMerge.mergeMeta(old, null, now = 9)
        assertEquals("p", none.poster)
        assertEquals(9L, none.fetchedAt)
        val found = old.copy(episodes = mapOf("2:1" to EpisodeMeta("Two", null, null)))
        assertEquals(setOf("1:1", "2:1"), ScanMerge.mergeMeta(old, found).episodes.keys)
        assertEquals(setOf("2:1"), ScanMerge.mergeMeta(old.copy(tmdbId = 6), found).episodes.keys)
        assertNull(ScanMerge.mergeMeta(null, null).tmdbId)
    }

    @Test
    fun `removing a folder leaves its neighbours alone`() {
        val file = File.createTempFile("library", ".json").apply { delete() }
        val store = LibraryStore(file)
        store.addRoot(LibraryRoot("smb://nas/Movies", LibraryKind.MOVIES))
        store.addRoot(LibraryRoot("smb://nas/Movies2", LibraryKind.MOVIES))
        store.replaceContents(listOf(movie("smb://nas/Movies/A", "a"), movie("smb://nas/Movies2/B", "b")), emptyList())
        store.removeRoot("smb://nas/Movies")
        assertEquals(listOf("b"), store.movies.map { it.key })
        file.delete()
    }

    @Test
    fun `a saved folder without an address doesn't stop the library loading`() {
        val file = File.createTempFile("library", ".json")
        file.writeText("""{"roots":[{"kind":"MOVIES"},{"uri":"smb://nas/TV","kind":"SHOWS"}]}""")
        assertEquals(listOf("smb://nas/TV"), LibraryStore(file).roots.map { it.uri })
        file.delete()
    }

    @Test
    fun `next up stays on an episode that was only opened briefly`() {
        val one = Episode(1, 1, file("f", "1"))
        val two = Episode(1, 2, file("f", "2"))
        val three = Episode(1, 3, file("f", "3"))
        val show = show("s", one, two, three)
        fun next(vararg records: PlaybackRecord) = Library.nextUpFor(show) { uri -> records.firstOrNull { it.uri == uri } }?.episode
        assertEquals(two, next(record("f/1", 1_000_000, 1)))
        assertEquals(two, next(record("f/1", 1_000_000, 1), record("f/2", 5_000, 2)))
        assertEquals(two, next(record("f/1", 1_000_000, 1), record("f/2", 300_000, 2)))
        assertEquals(three, next(record("f/2", 1_000_000, 2)))
        assertNull(next(record("f/3", 1_000_000, 2)))
        assertNull(next())
    }
}
