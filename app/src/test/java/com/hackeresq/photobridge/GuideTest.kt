package com.hackeresq.photobridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GuideTest {
    @Test
    fun marksOnlyEarlierStepsAsDone() {
        assertEquals("1. Wake the camera (done)", Guide.line(0, "Wake the camera", current = 1))
        assertEquals("2. Take a photo", Guide.line(1, "Take a photo", current = 1))
    }

    @Test
    fun followsTheWayToTheFirstPhoto() {
        val off = UiState()
        val searching = off.copy(running = true, wifi = WifiStatus.SEARCHING)
        val joined = searching.copy(wifi = WifiStatus.CONNECTED)
        assertEquals(0, Guide.firstPhotoStep(off))
        assertEquals(1, Guide.firstPhotoStep(searching))
        assertEquals(2, Guide.firstPhotoStep(joined))
        assertEquals(3, Guide.firstPhotoStep(joined.copy(cameraConnected = true)))
        assertNull(Guide.firstPhotoStep(joined.copy(serverError = "port in use")))
    }

    @Test
    fun followsTheDirectConnection() {
        val searching = UiState(running = true, direct = true, wifi = WifiStatus.SEARCHING)
        assertEquals(3, Guide.transferStep(searching))
        assertEquals(4, Guide.transferStep(searching.copy(wifi = WifiStatus.CONNECTED)))
        assertNull(Guide.transferStep(searching.copy(wifi = WifiStatus.CONNECTED, cameraConnected = true)))
    }

    @Test
    fun followsTheFtpConnection() {
        val searching = UiState(running = true, wifi = WifiStatus.SEARCHING)
        assertNull(Guide.transferStep(searching.copy(running = false)))
        assertEquals(0, Guide.transferStep(searching))
        assertEquals(2, Guide.transferStep(searching.copy(wifi = WifiStatus.CONNECTED)))
        assertNull(Guide.transferStep(searching.copy(wifi = WifiStatus.CONNECTED, cameraConnected = true)))
    }
}
