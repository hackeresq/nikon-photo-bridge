package com.hackeresq.photobridge

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CrashLogTest {
    private fun part(number: Int, content: ByteArray) =
        byteArrayOf((number shl 3 or 2).toByte(), content.size.toByte()) + content

    @Test
    fun readsWhyTheCameraCodeCrashed() {
        val signal = byteArrayOf(1 shl 3, 6) + part(2, "SIGABRT".toByteArray())
        val pid = byteArrayOf(5 shl 3, 0x85.toByte(), 0x4e)
        val tombstone = part(2, "phone".toByteArray()) + pid + part(10, signal) + part(14, "fdsan: closed".toByteArray())
        assertEquals("SIGABRT: fdsan: closed", CrashLog.nativeCause(tombstone))
        assertNull(CrashLog.nativeCause(pid))
    }

    @Test
    fun keepsTheLastCrash() {
        val app: Application = RuntimeEnvironment.getApplication()
        assertEquals(emptyList<String>(), CrashLog.load(app))
        CrashLog.save(app, RuntimeException("outer", IllegalStateException("inner")))
        val crash = CrashLog.load(app).single()
        assertTrue(crash, "RuntimeException: outer" in crash && "IllegalStateException: inner" in crash)
        assertTrue(crash, "CrashLogTest" in crash)
    }
}
