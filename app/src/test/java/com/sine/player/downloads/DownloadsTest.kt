package com.sine.player.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class DownloadsTest {
    private fun at(hour: Int, minute: Int = 0) = Calendar.getInstance(TimeZone.getTimeZone("Asia/Manila")).apply {
        set(2026, Calendar.OCTOBER, 20, hour, minute, 0)
        set(Calendar.MILLISECOND, 0)
    }

    @Test
    fun `overnight window is 1 to 6 AM`() {
        assertTrue(Schedule.inWindow(at(1)))
        assertTrue(Schedule.inWindow(at(5, 59)))
        assertFalse(Schedule.inWindow(at(6)))
        assertFalse(Schedule.inWindow(at(23)))
    }

    @Test
    fun `waits until the next 1 AM`() {
        assertEquals(0L, Schedule.delayUntilWindow(at(3)))
        assertEquals(2 * 3_600_000L, Schedule.delayUntilWindow(at(23)))
        assertEquals(30 * 60_000L, Schedule.delayUntilWindow(at(0, 30)))
        assertEquals(19 * 3_600_000L, Schedule.delayUntilWindow(at(6)))
    }

    @Test
    fun `round-trips the queue as JSON`() {
        val d = Download(
            sourceUri = "smb://nas/Media/Show/S01E01.mkv",
            title = "S01E01",
            folderUri = "smb://nas/Media/Show",
            fileName = "S01E01.mkv",
            localPath = "/storage/emulated/0/Android/data/com.sine.player/files/Movies/Show/S01E01.mkv",
            status = DownloadStatus.PAUSED,
            downloadedBytes = 1234,
            subtitles = listOf(DownloadedSubtitle("smb://nas/Media/Show/S01E01.en.srt", "S01E01.en.srt", "English · SRT", "en", false)),
        )
        assertEquals(d, DownloadStore.decode(DownloadStore.encode(d)))
    }

    private fun download(source: String, path: String) =
        Download(sourceUri = source, title = source, folderUri = null, fileName = path.substringAfterLast('/'), localPath = path)

    @Test
    fun `same-named episodes of different shows don't share a file`() {
        val file = java.io.File.createTempFile("downloads", ".json").apply { delete() }
        val store = DownloadStore(file)
        assertEquals(2, store.add(listOf(download("smb://nas/A/Season 1/01.mkv", "/m/Season 1/01.mkv"), download("smb://nas/B/Season 1/01.mkv", "/m/Season 1/01.mkv"))))
        store.add(listOf(download("smb://nas/C/Season 1/01.mkv", "/m/season 1/01.MKV")))
        assertEquals(listOf("/m/Season 1/01.mkv", "/m/Season 1 (2)/01.mkv", "/m/season 1 (3)/01.MKV"), store.items.map { it.localPath })
        file.delete()
    }

    @Test
    fun `an interrupted download goes back in the queue`() {
        val file = java.io.File.createTempFile("downloads", ".json").apply { delete() }
        val store = DownloadStore(file)
        store.add(listOf(download("a", "/m/a.mkv"), download("b", "/m/b.mkv")))
        store.items.forEach { d -> store.update(d.id) { it.copy(status = if (d.sourceUri == "a") DownloadStatus.RUNNING else DownloadStatus.PAUSED) } }
        store.requeueInterrupted()
        assertEquals(listOf(DownloadStatus.QUEUED, DownloadStatus.PAUSED), store.items.map { it.status })
        file.delete()
    }

    @Test
    fun `makes names safe for USB drives`() {
        assertEquals("What_ Movie_ (2024)", DownloadStore.safeName("What? Movie: (2024)"))
        assertEquals("a_b", DownloadStore.safeName("a/b."))
    }
}
