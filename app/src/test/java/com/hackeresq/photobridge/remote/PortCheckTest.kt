package com.hackeresq.photobridge.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.ServerSocket

class PortCheckTest {
    @Test
    fun recognisesARefusedConnection() {
        val port = ServerSocket(0).use { it.localPort }
        val result = PortCheck.run("127.0.0.1", port)
        assertEquals("refused", result.detail)
        assertNotNull(result.advice)
    }

    @Test
    fun hasNoAdviceWhenThePortIsOpen() {
        ServerSocket(0).use { assertNull(PortCheck.run("127.0.0.1", it.localPort).advice) }
    }
}
