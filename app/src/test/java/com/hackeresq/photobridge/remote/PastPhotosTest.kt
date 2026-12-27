package com.hackeresq.photobridge.remote

import com.hackeresq.photobridge.PastText
import com.hackeresq.photobridge.SavedPhotos
import com.hackeresq.photobridge.UiState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZonedDateTime

class PastPhotosTest {
    private val hours = PastRange(2, PastRange.Unit.HOURS)
    private val first = CameraPhoto("", "DSC_0001.JPG", 1, bytes = 1_000)
    private val second = CameraPhoto("", "DSC_0002.JPG", 2, bytes = 2_000)
    private val state get() = PastPhotos.state.value

    @After
    fun reset() {
        PastPhotos.screenOpen = false
        PastPhotos.stop()
        PastPhotos.choose(PastRange.TODAY)
        PastPhotos.choose(hours)
    }

    @Test
    fun worksOutTheTime() {
        val now = ZonedDateTime.parse("2026-12-25T11:42:00+01:00")
        fun start(range: PastRange) = range.start(now).toLocalDateTime().toString()
        assertEquals("2026-12-25T09:42", start(hours))
        assertEquals("2026-12-22T11:42", start(PastRange(3, PastRange.Unit.DAYS)))
        assertEquals("2026-12-25T00:00", start(PastRange.TODAY))
    }

    @Test
    fun countsUpAndDown() {
        val minutes = PastRange.Unit.MINUTES
        assertEquals(35, PastRange(30, minutes).more().amount)
        assertEquals(30, PastRange(33, minutes).less().amount)
        assertEquals(1, PastRange(5, minutes).less().amount)
        assertEquals(1, PastRange(1, PastRange.Unit.DAYS).less().amount)
        assertEquals(365, PastRange(900, PastRange.Unit.HOURS).with(PastRange.Unit.DAYS).amount)
    }

    @Test
    fun copiesWhatWasFound() {
        PastPhotos.choose(hours)
        assertFalse("only while the screen is open", PastPhotos.waiting)
        PastPhotos.screenOpen = true
        assertTrue(PastPhotos.searching)
        PastPhotos.found(PastRange.TODAY, FoundPhotos(listOf(first), 0))
        assertTrue("that was for another time", PastPhotos.searching)
        PastPhotos.found(hours, FoundPhotos(listOf(first, second), 3))
        assertFalse(PastPhotos.waiting)

        PastPhotos.start()
        PastPhotos.screenOpen = false
        assertTrue("goes on after leaving the screen", PastPhotos.waiting)
        PastPhotos.finished(first, saved = true)
        PastPhotos.finished(first, saved = true)
        assertEquals("1 of 2 photos copied", PastText.home(state))
        PastPhotos.finished(second, saved = false)
        assertEquals(PastState.Step.DONE, state.step)
        assertEquals("1 photo saved", PastText.home(state))
        assertFalse(PastPhotos.waiting)
    }

    @Test
    fun canBeStopped() {
        PastPhotos.found(hours, FoundPhotos(listOf(first, second), 0))
        PastPhotos.start()
        PastPhotos.stop()
        PastPhotos.finished(first, saved = true)
        assertEquals(PastState(range = hours), state)
    }

    @Test
    fun saysWhatItIsDoing() {
        val connected = UiState(running = true, direct = true, cameraConnected = true)
        fun title(state: PastState, bridge: UiState = connected, ftp: Boolean = false) =
            PastText.of(state, bridge, ftp, "DCIM/Nikon") { "$it B" }.title
        assertEquals("Not connected", title(PastState(), UiState()))
        assertEquals("Not over FTP", title(PastState(), UiState(running = true), ftp = true))
        assertEquals("Getting connected", title(PastState(), connected.copy(cameraConnected = false)))
        assertEquals("Looking for photos", title(PastState()))
        assertEquals("Nothing new", title(PastState(found = FoundPhotos(emptyList(), 2))))
        assertEquals("No photos from this time", title(PastState(found = FoundPhotos(emptyList(), 0))))
        fun copying(bridge: UiState) = PastText.of(PastState(PastState.Step.COPYING), bridge, false, "") { "" }.detail
        assertTrue(copying(connected).endsWith("New photos you take still arrive."))
        assertTrue(copying(connected.copy(onlyPast = true)).endsWith("disconnects from the camera when this is done."))
        fun detail(state: PastState, bridge: UiState) = PastText.of(state, bridge, false, "DCIM/Nikon") { "" }.detail
        val done = PastState(PastState.Step.DONE, total = 1)
        assertFalse("Receive photos" in detail(done, connected))
        assertTrue("Receive photos is off" in detail(done, connected.copy(onlyPast = true)))
        val unread = PastState(found = FoundPhotos(emptyList(), 0, unreadable = 2))
        assertTrue("no answer about 2 files" in detail(unread, connected))
        val found = PastText.of(PastState(found = FoundPhotos(listOf(first, second), 1)), connected, false, "") { "$it B" }
        assertEquals("2 photos to get", found.title)
        assertEquals("About 3000 B. 1 more from this time is already on your phone and will be skipped.", found.detail)
    }

    @Test
    fun recognizesPhotosThatAreOnThePhone() {
        val day = 24 * 3_600_000L
        fun saved(name: String, takenAt: Long?, bytes: Long) =
            SavedPhotos(mapOf(SavedPhotos.key(name) to listOf(SavedPhotos.Saved(takenAt, bytes))))
        val photo = CameraPhoto("", "DSC_0001.JPG", 1, takenAt = 100 * day, bytes = 1_000)
        assertTrue(photo in saved("DSC_0001.JPG", 100 * day + 3_600_000, 1_100))
        assertTrue("saved a second time", photo in saved("DSC_0001 (1).JPG", null, 1_000))
        assertFalse("the numbers started again", photo in saved("DSC_0001.JPG", 10 * day, 1_000))
        assertFalse("cut off", photo in saved("DSC_0001.JPG", 100 * day, 300))
        assertTrue(photo.copy(name = "DSC_0001.HIF") in saved("DSC_0001.heic", 100 * day, 1_000))
    }
}
