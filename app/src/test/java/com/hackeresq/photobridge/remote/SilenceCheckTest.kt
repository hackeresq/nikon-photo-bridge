package com.hackeresq.photobridge.remote

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SilenceCheckTest {
    private val check = SilenceCheck()

    @Test
    fun noticesThatTheCameraWasOff() {
        assertFalse(check.answered(newPhoto = false))
        check.refused()
        assertFalse("once can happen", check.answered(newPhoto = false))
        repeat(3) { check.refused() }
        assertTrue(check.answered(newPhoto = false))
        assertFalse(check.answered(newPhoto = false))
    }

    @Test
    fun noticesPhotosThatWereNotReported() {
        assertFalse(check.missedSome(100))
        assertFalse(check.missedSome(100))
        assertFalse("the report may be on its way", check.missedSome(101))
        assertTrue(check.missedSome(101))
    }

    @Test
    fun isFineWithPhotosThatWereReported() {
        check.missedSome(100)
        check.answered(newPhoto = true)
        assertFalse(check.missedSome(102))
        assertFalse(check.missedSome(103))
        check.answered(newPhoto = true)
        assertFalse("late, but reported", check.missedSome(103))
        check.tookPhoto()
        assertFalse("taken from the phone", check.missedSome(104))
        assertFalse(check.missedSome(104))
        assertFalse("deleted on the camera", check.missedSome(90))
        assertFalse(check.missedSome(90))
    }
}
