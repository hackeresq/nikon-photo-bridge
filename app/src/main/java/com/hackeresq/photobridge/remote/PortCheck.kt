package com.hackeresq.photobridge.remote

import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/** Finds out why the camera's remote control port could not be opened, which libgphoto2 does not report. */
object PortCheck {
    const val PTP_IP_PORT = 15740

    /** [advice] is for the user, [detail] for the connection log. */
    data class Result(val advice: String?, val detail: String)

    fun run(address: String, port: Int = PTP_IP_PORT, timeoutMs: Int = 3_000): Result = try {
        Socket().use {
            it.connect(InetSocketAddress(address, port), timeoutMs)
            Result(null, "open, from ${it.localAddress.hostAddress}")
        }
    } catch (e: SocketTimeoutException) {
        Result("The camera did not answer. Check that it is awake and close by, then try again.", "no answer")
    } catch (e: ConnectException) {
        if (e.isRefusal()) {
            Result(
                "The camera is on this Wi-Fi but remote control is off. It is probably still set to FTP. " +
                    "End that, then turn on Connect to smart device > Wi-Fi connection.",
                "refused",
            )
        } else {
            Result(null, e.message ?: "failed")
        }
    } catch (e: IOException) {
        Result(null, e.toString())
    }

    private fun ConnectException.isRefusal() = generateSequence<Throwable>(this) { it.cause }
        .any { it.message.orEmpty().contains("refused", ignoreCase = true) }
}
