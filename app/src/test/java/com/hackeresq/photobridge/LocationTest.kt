package com.hackeresq.photobridge

import androidx.exifinterface.media.ExifInterface
import com.hackeresq.photobridge.location.CameraFinder
import com.hackeresq.photobridge.location.ClockMessage
import com.hackeresq.photobridge.location.ExifLocation
import com.hackeresq.photobridge.location.Fix
import com.hackeresq.photobridge.location.FixHistory
import com.hackeresq.photobridge.location.HandshakeMessage
import com.hackeresq.photobridge.location.LocationMessage
import com.hackeresq.photobridge.location.NikonHandshake
import com.hackeresq.photobridge.location.PairingStore
import com.hackeresq.photobridge.location.PhoneIdentity
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LocationTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val taken = Instant.parse("2026-12-24T18:30:00Z").toEpochMilli()
    private val fix = Fix(37.774929, -122.419416, 16.4, 5f, taken)

    private fun photo(name: String): File = folder.newFile(name).also { file ->
        javaClass.getResourceAsStream("/$name")!!.use { it.copyTo(file.outputStream()) }
    }

    private fun tagged(name: String, fix: Fix): File {
        val original = photo(name)
        val result = folder.newFile("tagged-$name")
        result.outputStream().use { ExifLocation.read(original)!!.with(fix)!!.write(original, it) }
        return result
    }

    @Test
    fun readsWhenThePhotoWasTaken() {
        assertEquals(taken, ExifLocation.read(photo("photo_plain.jpg"))!!.takenAt())
    }

    @Test
    fun addsALocationOtherAppsCanRead() {
        for (name in listOf("photo_plain.jpg", "photo_gps_entry.jpg")) {
            val exif = ExifInterface(tagged(name, fix))
            val (latitude, longitude) = exif.latLong!!
            assertEquals(name, fix.latitude, latitude, 0.00001)
            assertEquals(name, fix.longitude, longitude, 0.00001)
            assertEquals(name, 16.4, exif.getAltitude(0.0), 0.1)
            assertEquals(name, "2026:12:24 10:30:00", exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
            assertEquals(name, "NIKON Z5_2", exif.getAttribute(ExifInterface.TAG_MODEL))
        }
    }

    @Test
    fun leavesThePictureItselfAlone() {
        val original = photo("photo_plain.jpg").readBytes()
        val changed = tagged("photo_plain.jpg".also { File(folder.root, it).delete() }, fix).readBytes()
        val exif = String(original, Charsets.ISO_8859_1).indexOf("Exif\u0000\u0000") - 4
        val length = (original[exif + 2].toInt() and 0xFF shl 8) + (original[exif + 3].toInt() and 0xFF)
        val picture = original.copyOfRange(exif + 2 + length, original.size)
        assertArrayEquals(original.copyOf(exif), changed.copyOf(exif))
        assertArrayEquals(picture, changed.copyOfRange(changed.size - picture.size, changed.size))
    }

    @Test
    fun ignoresFilesThatAreNotJpegs() {
        assertNull(ExifLocation.read(folder.newFile("a.nef").apply { writeBytes(ByteArray(100)) }))
        assertNull(ExifLocation.read(folder.newFile("empty.jpg")))
    }

    @Test
    fun picksTheBestFixForThePhoto() {
        val history = FixHistory()
        assertNull(history.at(taken))
        val rough = fix.copy(accuracy = 80f, time = taken + 1_000)
        val exact = fix.copy(accuracy = 4f, time = taken + 20_000)
        val later = fix.copy(accuracy = 1f, time = taken + 300_000)
        listOf(rough, exact, later).forEach(history::add)
        assertEquals(exact, history.at(taken))
        assertEquals(later, history.at(taken + 600_000))
        assertNull("too long ago", history.at(taken + 3_600_000))
    }

    @Test
    fun answersARealCamera() {
        // Recorded from a Z50II by the nsg project.
        val handshake = NikonHandshake(PhoneIdentity(0x3c3ae501, 0x3fdaa451), timestamp = 0x677da144ec13e1dbL)
        val challenge = HandshakeMessage(2, 0xb9943d5e8026fa29uL.toLong(), 0xa8b3f2e4.toInt(), 0x16d56a13)
        assertEquals(
            HandshakeMessage(3, 0x677da144ec13e1dbL, 0x79f1ad53, 0x23838a35),
            handshake.answer(challenge),
        )
        assertNull(handshake.answer(challenge.copy(nonce = 1)))
        assertEquals(challenge, HandshakeMessage.decode(challenge.encode()))
    }

    /** The example values from tagalong's tests, which were checked against a D780. */
    @Test
    fun readsTheWifiDetailsFromTheCamera() {
        val handshake = NikonHandshake(PhoneIdentity(0x33221100, 0x77665544), timestamp = 0xa8a7a6a5a4a3a2a1uL.toLong())
        val last = HandshakeMessage(4, 0, 0x3737392d, 0x00303638)
        val details = listOf(
            "034b5f8fbf34dcf70b478bac8b262e9ab125abb8b459903472d05a07836e861b",
            "58172b286764b03ff0ea84094281f8540d19718cac9635a1e714cc9ee03c3048",
            "a2030d432fc7ab9f34da8547b16d8d31b1c82f26f1d53a1f8d4af4065368c525",
            "0f00000000",
        ).joinToString("").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        assertNull("before the handshake", handshake.wifiNetwork(details, last))
        assertNotNull(
            handshake.answer(HandshakeMessage(2, 0xb8b7b6b5b4b3b2b1uL.toLong(), 0x59e551a2uL.toInt(), 0xaa02edf2uL.toInt())),
        )
        assertEquals(CameraNetwork("EXAMPLE_0000000_Camera", "EXAMPLEPSK"), handshake.wifiNetwork(details, last))
        assertNull("wrong key", handshake.wifiNetwork(details, last.copy(nonce = 1)))
        assertNull("cut short", handshake.wifiNetwork(details.copyOf(20), last))
    }

    @Test
    fun identifiesItselfTheWayCamerasExpect() {
        repeat(20) { assertEquals(1, PhoneIdentity.create().broadcast[0].toInt()) }
    }

    @Test
    fun encodesTheLocationForTheCamera() {
        val message = LocationMessage.encode(fix.copy(latitude = -33.5, longitude = 151.25, altitude = -3.0))
        val start = byteArrayOf(0x7F, 0, 'S'.code.toByte(), 33, 30, 0, 0, 'E'.code.toByte(), 151.toByte(), 15, 0, 0, 4)
        assertEquals(41, message.size)
        assertArrayEquals(start, message.copyOf(start.size))
        assertArrayEquals(byteArrayOf('M'.code.toByte(), 3, 0), message.copyOfRange(13, 16))
        assertArrayEquals(byteArrayOf(0xEA.toByte(), 7, 12, 24, 18, 30, 0), message.copyOfRange(16, 23))
        assertEquals("WGS-84", String(message, 25, 6))
    }

    @Test
    fun recognisesThePairedCamera() {
        val me = PhoneIdentity(0x3c3ae501, 1)
        fun match(wanted: ByteArray?, name: String?, saved: String? = "Z5_2_1234567", bonded: Boolean = false) =
            CameraFinder.match(wanted, name, me, saved) { bonded }
        val other = byteArrayOf(1, 2, 3, 4, 0)
        assertEquals(CameraFinder.Match.ID, match(me.broadcast + 0, null))
        assertEquals("still asks for an earlier pairing", CameraFinder.Match.NAME, match(other, "Z5_2_1234567"))
        assertEquals(CameraFinder.Match.NAME, match(null, "Z5_2_1234567"))
        assertEquals("paired with an older version", CameraFinder.Match.NAME, match(other, "Z5_2_1", null, bonded = true))
        assertEquals(CameraFinder.Match.OTHER, match(other, "Z8_7654321"))
        assertEquals(CameraFinder.Match.UNSURE, match(other, null))
    }

    @Test
    fun keepsItsIdentityWhenPairingAgain() {
        val store = PairingStore(RuntimeEnvironment.getApplication())
        assertFalse(store.paired)
        val first = store.identity
        assertFalse(store.paired)
        store.pairedWith("Z5_2_1234567")
        assertTrue(store.paired)
        store.pairedWith("Z5_2_1234567")
        assertEquals(first, store.identity)
    }

    @Test
    fun writesTheClockAsUtcWithTheTimeZone() {
        fun clock(time: String, zone: String) =
            ClockMessage.encode(Instant.parse(time).toEpochMilli(), ZoneId.of(zone)).map { it.toInt() }
        val year = listOf(2026 and 0xFF, 2026 shr 8).map { it.toByte().toInt() }
        assertEquals(year + listOf(12, 24, 18, 30, 5, 0, -8, 0), clock("2026-12-24T18:30:05Z", "America/Los_Angeles"))
        assertEquals("summer time", year + listOf(7, 1, 18, 30, 5, 0, -7, 0), clock("2026-07-01T18:30:05Z", "America/Los_Angeles"))
        assertEquals(year + listOf(12, 24, 18, 30, 5, 0, 5, 30), clock("2026-12-24T18:30:05Z", "Asia/Kolkata"))
    }

    @Test
    fun recognisesShortenedNames() {
        assertTrue(CameraFinder.sameName("Z5_2_1234567", "z5_2_123"))
        assertFalse(CameraFinder.sameName("Z5_2_1234567", "Z8_7654321"))
        assertFalse(CameraFinder.sameName(null, "Z8"))
    }
}
