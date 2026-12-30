package com.hackeresq.photobridge.location

import android.content.Context
import com.hackeresq.photobridge.HomeText
import com.hackeresq.photobridge.Settings
import com.hackeresq.photobridge.UiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CameraWatchTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun onlyWhenAskedForAndNotWithFtp() {
        val on = Settings(backgroundSharing = true)
        assertTrue(CameraWatch.isWanted(on))
        assertFalse("off by default", CameraWatch.isWanted(Settings()))
        assertFalse(CameraWatch.isWanted(on.copy(shareLocation = false)))
        assertFalse(CameraWatch.isWanted(on.copy(useFtp = true)))
        Settings.save(context, on)
        assertTrue(Settings.load(context).backgroundSharing)
        PairingStore(context).pairedWith("Z5_2_1")
        assertFalse("Android has not allowed it yet", CameraWatch.switchedOn(context))
    }

    @Test
    fun asksASleepingCameraLessOften() {
        val minutes = (1..12).map { CameraWatch.waitAfter(it) / 60_000 }
        assertEquals(listOf<Long>(1, 2, 5, 5, 5, 5, 5, 5, 5, 5, 15, 15), minutes)
    }

    @Test
    fun saysThatItIsListening() {
        fun text(share: ShareState) = HomeText.location(true, true, false, UiState(), share, null, listening = true)
        assertEquals("Not sent yet. Waiting for the camera.", text(ShareState()))
        assertEquals("Looking for the camera", text(ShareState(phase = SharePhase.LOOKING)))
    }
}
