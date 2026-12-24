package com.hackeresq.photobridge.location

import java.io.DataInputStream
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.roundToLong

/** Where the phone was at one moment. [time] is in milliseconds since 1970. */
data class Fix(val latitude: Double, val longitude: Double, val altitude: Double?, val accuracy: Float, val time: Long)

/**
 * Adds a location to a JPEG photo without touching anything else in it. The GPS entries are
 * appended to the end of the photo's EXIF block, so the picture itself, Nikon's own data and
 * the thumbnail stay byte for byte the same.
 */
class ExifLocation private constructor(private val head: ByteArray, private val segment: Int) {
    /** A new beginning for the photo. The rest of it follows from byte [resumeAt] of the original. */
    class Patch(val head: ByteArray, val resumeAt: Long) {
        fun write(original: File, out: OutputStream) {
            out.write(head)
            original.inputStream().use {
                it.channel.position(resumeAt)
                it.copyTo(out, 256 * 1024)
            }
        }
    }

    private val tiff = segment + 10
    private val end = segment + 2 + u16be(head, segment + 2)
    private val order =
        if (head[tiff] == 'I'.code.toByte()) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
    private val data: ByteBuffer = ByteBuffer.wrap(head, tiff, end - tiff).slice().order(order)

    private class Entry(val at: Int, val tag: Int, val count: Int)

    private fun entries(ifd: Int): List<Entry> {
        val count = data.getShort(ifd).toInt() and 0xFFFF
        return List(count) { i ->
            val at = ifd + 2 + 12 * i
            Entry(at, data.getShort(at).toInt() and 0xFFFF, data.getInt(at + 4))
        }
    }

    private fun text(entry: Entry): String {
        val start = if (entry.count <= 4) entry.at + 8 else data.getInt(entry.at + 8)
        val bytes = ByteArray(entry.count) { data.get(start + it) }
        return String(bytes, Charsets.US_ASCII).trimEnd('\u0000', ' ')
    }

    /** When the photo was taken, by the camera's clock. */
    fun takenAt(phoneZone: ZoneId = ZoneId.systemDefault()): Long? = runCatching {
        val exif = entries(data.getInt(4)).first { it.tag == TAG_EXIF_IFD }
        val details = entries(data.getInt(exif.at + 8))
        val local = LocalDateTime.parse(text(details.first { it.tag == TAG_TAKEN }), EXIF_TIME)
        val zone = details.firstOrNull { it.tag == TAG_TAKEN_OFFSET }
            ?.let { runCatching { ZoneOffset.of(text(it)) }.getOrNull() }
            ?: phoneZone
        local.atZone(zone).toInstant().toEpochMilli()
    }.getOrNull()

    /** Returns null if the photo's EXIF block has no room left or is not laid out as expected. */
    fun with(fix: Fix): Patch? = runCatching {
        val old = ByteArray(end - tiff) { data.get(it) }
        val gpsAt = old.size + old.size % 2
        val main = data.getInt(4)
        val mainEntries = entries(main)
        val pointer = mainEntries.firstOrNull { it.tag == TAG_GPS_IFD }
        val gps = gpsBlock(fix, gpsAt)

        var added = ByteArray(gpsAt - old.size) + gps
        val patched = ByteBuffer.wrap(old).order(order)
        if (pointer != null) {
            patched.putInt(pointer.at + 8, gpsAt)
        } else {
            // There is no entry to point at the location, so add a main table that has one.
            val table = ByteBuffer.allocate(2 + 12 * (mainEntries.size + 1) + 4).order(order)
            table.putShort((mainEntries.size + 1).toShort())
            val (before, after) = mainEntries.partition { it.tag < TAG_GPS_IFD }
            before.forEach { table.put(old, it.at, 12) }
            table.putShort(TAG_GPS_IFD.toShort()).putShort(TYPE_LONG).putInt(1).putInt(gpsAt)
            after.forEach { table.put(old, it.at, 12) }
            table.putInt(data.getInt(main + 2 + 12 * mainEntries.size))
            patched.putInt(4, gpsAt + gps.size)
            added += table.array()
        }

        val length = end - segment - 2 + added.size
        if (length > 0xFFFF) return null
        val start = head.copyOf(tiff)
        start[segment + 2] = (length shr 8).toByte()
        start[segment + 3] = length.toByte()
        Patch(start + old + added, end.toLong())
    }.getOrNull()

    /** The GPS table followed by the values that do not fit inside it. */
    private fun gpsBlock(fix: Fix, at: Int): ByteArray {
        val time = Instant.ofEpochMilli(fix.time).atOffset(ZoneOffset.UTC)
        val altitude = fix.altitude
        val values = buildList {
            add(Value(0, TYPE_BYTE, 4, byteArrayOf(2, 3, 0, 0)))
            add(Value(1, TYPE_ASCII, 2, ascii(if (fix.latitude < 0) "S" else "N")))
            add(Value(2, TYPE_RATIONAL, 3, degrees(fix.latitude)))
            add(Value(3, TYPE_ASCII, 2, ascii(if (fix.longitude < 0) "W" else "E")))
            add(Value(4, TYPE_RATIONAL, 3, degrees(fix.longitude)))
            if (altitude != null) {
                add(Value(5, TYPE_BYTE, 1, byteArrayOf(if (altitude < 0) 1 else 0)))
                add(Value(6, TYPE_RATIONAL, 1, rationals((abs(altitude) * 10).roundToLong() to 10L)))
            }
            val clock = rationals(time.hour.toLong() to 1L, time.minute.toLong() to 1L, time.second.toLong() to 1L)
            add(Value(7, TYPE_RATIONAL, 3, clock))
            add(Value(18, TYPE_ASCII, 7, ascii("WGS-84")))
            add(Value(29, TYPE_ASCII, 11, ascii(EXIF_DATE.format(time))))
        }
        val tableSize = 2 + 12 * values.size + 4
        val padded = values.sumOf { if (it.bytes.size > 4) it.bytes.size + it.bytes.size % 2 else 0 }
        val out = ByteBuffer.allocate(tableSize + padded).order(order)
        out.putShort(values.size.toShort())
        var next = tableSize
        for (value in values) {
            out.putShort(value.tag).putShort(value.type).putInt(value.count)
            if (value.bytes.size <= 4) {
                out.put(value.bytes.copyOf(4))
            } else {
                out.putInt(at + next)
                value.bytes.forEachIndexed { i, b -> out.put(next + i, b) }
                next += value.bytes.size + value.bytes.size % 2
            }
        }
        out.putInt(0)
        return out.array()
    }

    private class Value(val tag: Short, val type: Short, val count: Int, val bytes: ByteArray)

    private fun ascii(text: String) = text.toByteArray(Charsets.US_ASCII) + 0

    private fun degrees(value: Double): ByteArray {
        // Work in ten-thousandths of a second so rounding never produces 60 seconds.
        val total = (abs(value) * 3600 * 10_000).roundToLong()
        val perMinute = 60L * 10_000
        return rationals(
            total / (60 * perMinute) to 1L,
            total / perMinute % 60 to 1L,
            total % perMinute to 10_000L,
        )
    }

    private fun rationals(vararg values: Pair<Long, Long>): ByteArray =
        ByteBuffer.allocate(8 * values.size).order(order).apply {
            values.forEach { (top, bottom) -> putInt(top.toInt()).putInt(bottom.toInt()) }
        }.array()

    companion object {
        private const val TAG_EXIF_IFD = 0x8769
        private const val TAG_GPS_IFD = 0x8825
        private const val TAG_TAKEN = 0x9003
        private const val TAG_TAKEN_OFFSET = 0x9011
        private const val TYPE_BYTE: Short = 1
        private const val TYPE_ASCII: Short = 2
        private const val TYPE_LONG: Short = 4
        private const val TYPE_RATIONAL: Short = 5
        private const val MAX_HEAD = 256 * 1024
        private val EXIF_TIME = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")
        private val EXIF_DATE = DateTimeFormatter.ofPattern("yyyy:MM:dd")
        private val EXIF_MARK = byteArrayOf('E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0)

        /** Finds the EXIF block of a JPEG. Returns null for other files, including RAW. */
        fun read(file: File): ExifLocation? = runCatching {
            val head = file.inputStream().buffered().use { input ->
                val bytes = ByteArray(minOf(file.length(), MAX_HEAD.toLong()).toInt())
                DataInputStream(input).readFully(bytes)
                bytes
            }
            if (u16be(head, 0) != 0xFFD8) return null
            var at = 2
            while (at + 10 <= head.size) {
                val marker = u16be(head, at)
                if (marker < 0xFFE0 || marker > 0xFFEF) return null // past the headers
                val next = at + 2 + u16be(head, at + 2)
                if (marker == 0xFFE1 && head.copyOfRange(at + 4, at + 10).contentEquals(EXIF_MARK)) {
                    return if (next <= head.size) ExifLocation(head, at) else null
                }
                at = next
            }
            null
        }.getOrNull()

        private fun u16be(bytes: ByteArray, at: Int) =
            (bytes[at].toInt() and 0xFF shl 8) or (bytes[at + 1].toInt() and 0xFF)
    }
}
