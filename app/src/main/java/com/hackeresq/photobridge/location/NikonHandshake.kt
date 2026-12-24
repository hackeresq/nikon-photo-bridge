package com.hackeresq.photobridge.location

import android.annotation.SuppressLint
import com.hackeresq.photobridge.CameraNetwork
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs
import kotlin.math.roundToInt

// The handshake and message layouts in this file are adapted from nsg (Nikon Smart GPS),
// https://github.com/hurui200320/nsg, by Rui Hu, HowenXu and contributors, licensed under the
// GNU Affero General Public License, version 3. nsg builds on https://github.com/gkoh/furble.
// How the Wi-Fi details are protected follows tagalong, Copyright 2026 Marcelo, licensed under the
// Apache License, version 2.0.

/** How the camera recognises this app. Kept after pairing. */
data class PhoneIdentity(val device: Int, val nonce: Int) {
    /** The camera puts these bytes in its Bluetooth broadcast when it is looking for this phone. */
    val broadcast: ByteArray
        get() = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(device).array()

    companion object {
        fun create(random: SecureRandom = SecureRandom()) =
            // Cameras expect the first byte sent to be 1.
            PhoneIdentity(device = (random.nextInt() and 0xFF.inv()) or 1, nonce = random.nextInt())
    }
}

/** One 17-byte message of the handshake. */
data class HandshakeMessage(val stage: Int, val timestamp: Long, val device: Int, val nonce: Int) {
    fun encode(): ByteArray = ByteBuffer.allocate(SIZE).order(ByteOrder.LITTLE_ENDIAN)
        .put(stage.toByte()).putLong(timestamp).putInt(device).putInt(nonce).array()

    companion object {
        private const val SIZE = 17

        fun decode(bytes: ByteArray): HandshakeMessage? {
            if (bytes.size != SIZE) return null
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            return HandshakeMessage(b.get().toInt(), b.getLong(), b.getInt(), b.getInt())
        }
    }
}

/** Proves to the camera that this app speaks its smart device protocol. */
@SuppressLint("GetInstance") // The camera dictates the cipher.
class NikonHandshake(identity: PhoneIdentity, timestamp: Long = SecureRandom().nextLong()) {
    private val cipher = Cipher.getInstance("Blowfish/ECB/NoPadding").apply {
        init(Cipher.ENCRYPT_MODE, SecretKeySpec(KEY, "Blowfish"))
    }

    val opening = HandshakeMessage(1, timestamp, identity.device, identity.nonce)

    private var challenge: HandshakeMessage? = null
    private var saltIndex = 0

    /** The answer to the camera's challenge, or null if the challenge is not a genuine one. */
    fun answer(challenge: HandshakeMessage): HandshakeMessage? {
        val index = SALTS.indexOfFirst {
            hash(it, challenge.timestamp, opening.timestamp) == (challenge.device to challenge.nonce)
        }
        if (index < 0) return null
        this.challenge = challenge
        saltIndex = index
        val (device, nonce) = hash(SALTS[index], opening.timestamp, challenge.timestamp)
        return HandshakeMessage(3, opening.timestamp, device, nonce)
    }

    /**
     * The Wi-Fi network in the [details] the camera sent, or null if they do not make sense. They are
     * encrypted for this connection only, with [last] being the camera's last handshake message.
     */
    fun wifiNetwork(details: ByteArray, last: HandshakeMessage): CameraNetwork? {
        val challenge = challenge ?: return null
        if (details.size < 98 || details[0].toInt() and 1 == 0) return null
        val times = (opening.timestamp shl 32) or (challenge.timestamp and 0xFFFFFFFFL)
        val key = chain(
            java.lang.Long.reverseBytes(together(last)),
            java.lang.Long.reverseBytes(together(opening)),
            java.lang.Long.reverseBytes((times and 0xFFL.inv()) or saltIndex.toLong()),
        )
        fun text(from: Int, to: Int): String {
            val cipher = Cipher.getInstance("Blowfish/CBC/NoPadding")
            val secret = SecretKeySpec(ByteBuffer.allocate(8).putLong(key).array(), "Blowfish")
            cipher.init(Cipher.DECRYPT_MODE, secret, IvParameterSpec(ByteArray(8)))
            return String(cipher.doFinal(details, from, to - from), Charsets.ISO_8859_1).substringBefore('\u0000')
        }
        val ssid = text(1, 33)
        val password = text(33, 97)
        val readable = (ssid + password).all { it in ' '..'~' }
        if (!readable || ssid.isEmpty() || (password.isNotEmpty() && password.length !in 8..63)) return null
        return CameraNetwork(ssid, password, wpa3 = details[97].toInt() == WPA3)
    }

    private fun together(message: HandshakeMessage): Long =
        (message.nonce.toLong() shl 32) or (message.device.toLong() and 0xFFFFFFFFL)

    private fun hash(salt: Long, first: Long, second: Long): Pair<Int, Int> {
        // The camera hashes the timestamps in the byte order they are sent in.
        val state = chain(salt, java.lang.Long.reverseBytes(first), java.lang.Long.reverseBytes(second))
        return Integer.reverseBytes((state ushr 32).toInt()) to Integer.reverseBytes(state.toInt())
    }

    private fun chain(vararg blocks: Long): Long {
        var state = 0x01020304_05060708L
        for (block in blocks) {
            val input = ByteBuffer.allocate(8).putLong(block xor state).array()
            state = ByteBuffer.wrap(cipher.doFinal(input)).getLong()
        }
        return state
    }

    private companion object {
        const val WPA3 = 2
        val KEY = byteArrayOf(-1, -1, 0xAA.toByte(), 0x55, 0x11, 0x22, 0x33, 0)
        val SALTS = listOf(
            0x704066e4_0433d552UL, 0xed4b8fac_15f7e47bUL, 0x24471f11_8b5ea1fcUL, 0x05960c31_2b8c7f41UL,
            0xfda588c1_eba8b1f3UL, 0x99166056_1bd3d550UL, 0xcd32687f_a9e28a30UL, 0x2a8fe834_dec7ebf4UL,
        ).map { it.toLong() }
    }
}

/** The 41-byte location message. */
object LocationMessage {
    fun encode(fix: Fix): ByteArray {
        val time = Instant.ofEpochMilli(fix.time).atOffset(ZoneOffset.UTC)
        val altitude = (fix.altitude ?: 0.0).roundToInt()
        return ByteBuffer.allocate(41).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x007F) // every field below is present
            putCoordinate(fix.latitude, 'N', 'S')
            putCoordinate(fix.longitude, 'E', 'W')
            put(4) // satellites, which Android does not report
            put((if (altitude < 0) 'M' else 'P').code.toByte())
            putShort(abs(altitude).coerceAtMost(0xFFFF).toShort())
            putShort(time.year.toShort())
            put(time.monthValue.toByte()).put(time.dayOfMonth.toByte())
            put(time.hour.toByte()).put(time.minute.toByte()).put(time.second.toByte())
            put(0) // hundredths of a second
            put(1) // valid
            put("WGS-84".toByteArray(Charsets.US_ASCII))
        }.array()
    }

    /** Degrees, minutes, then hundredths and ten-thousandths of a minute. */
    private fun ByteBuffer.putCoordinate(value: Double, positive: Char, negative: Char) {
        val total = (abs(value) * 60 * 10_000).toLong()
        put((if (value < 0) negative else positive).code.toByte())
        put((total / 600_000).toByte())
        put((total / 10_000 % 60).toByte())
        put((total / 100 % 100).toByte())
        put((total % 100).toByte())
    }
}

/** The 10-byte message that sets the camera's clock. */
object ClockMessage {
    /**
     * The time in UTC, then the time zone. Summer time is counted as part of the time zone rather than
     * sent separately: it is not known how the camera combines the two, and this way it need not.
     */
    fun encode(time: Long, zone: ZoneId): ByteArray {
        val utc = Instant.ofEpochMilli(time).atOffset(ZoneOffset.UTC)
        val offset = zone.rules.getOffset(utc.toInstant()).totalSeconds / 60
        return ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(utc.year.toShort())
            put(utc.monthValue.toByte()).put(utc.dayOfMonth.toByte())
            put(utc.hour.toByte()).put(utc.minute.toByte()).put(utc.second.toByte())
            put(0) // summer time
            put((offset / 60).toByte()).put(abs(offset % 60).toByte())
        }.array()
    }
}
