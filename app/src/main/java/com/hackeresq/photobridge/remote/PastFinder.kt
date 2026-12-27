package com.hackeresq.photobridge.remote

import com.hackeresq.photobridge.ftp.MediaTypes
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs

/**
 * Finds photos by when they were taken. The camera only tells that for one file at a time, so this starts
 * with the newest and remembers what it has seen. [look] returns null for folders.
 */
class PastFinder(private val filesByCard: () -> List<IntArray>, private val look: (Int) -> CameraPhoto?) {
    private val known = HashMap<Int, CameraPhoto?>()

    /** Files the last search got no answer about. It tries them again the next time. */
    var unreadable = 0
        private set
    private var undated = 0
    private var checked = 0

    /** Returns null if [keepGoing] ended it. That is called with the number of files looked at so far. */
    fun find(since: Long, keepGoing: (Int) -> Boolean): List<CameraPhoto>? {
        val found = mutableListOf<CameraPhoto>()
        checked = 0
        unreadable = 0
        undated = 0
        for (files in filesByCard()) {
            // The camera numbers its files in the order they are saved.
            val newestFirst = files.sortedByDescending { it.toUInt() }
            var older = 0
            for ((index, handle) in newestFirst.withIndex()) {
                if (!keepGoing(checked++)) return null
                val photo = details(handle) ?: continue
                if (photo.takenAt == 0L) {
                    undated++
                    continue
                }
                if (photo.takenAt >= since) {
                    found += photo
                    older = 0
                } else if (++older == ENOUGH) {
                    // With several folders the numbers may not follow the dates, so try some of the others first.
                    if (sample(newestFirst.drop(index + 1)).none { (details(it)?.takenAt ?: 0) >= since }) break
                    older = 0
                }
            }
        }
        return found
    }

    private fun details(handle: Int): CameraPhoto? {
        if (handle !in known) {
            val before = unreadable
            val photo = lookTwice(handle)
            if (unreadable > before) return null
            known[handle] = photo // null for a folder
        }
        return known[handle]
    }

    /** The camera can refuse while it is busy. One file that cannot be read should not end the search. */
    private fun lookTwice(handle: Int): CameraPhoto? {
        repeat(2) {
            try {
                return look(handle)
            } catch (e: GPhotoException) {
                if (e.isNetworkError) throw e
            }
        }
        unreadable++
        return null
    }

    /** What the last search came to, for the log. */
    fun report(since: Long, missing: List<CameraPhoto>, onPhone: List<CameraPhoto>): String {
        val start = Instant.ofEpochMilli(since).atZone(ZoneId.systemDefault()).format(SINCE)
        return "Past photos since $start: checked $checked files. To get: ${numbers(missing)}. " +
            "On the phone: ${numbers(onPhone)}. Unreadable: $unreadable. Without a date: $undated"
    }

    private fun numbers(photos: List<CameraPhoto>): String {
        val listed = photos.takeLast(LISTED).joinToString(" ") { it.shot.substringAfterLast('_') }
        return if (photos.isEmpty()) "0" else "${photos.size} (${if (photos.size > LISTED) "... " else ""}$listed)"
    }

    private fun sample(files: List<Int>) = files.filterIndexed { index, _ -> index % (files.size / SAMPLES + 1) == 0 }

    companion object {
        private const val ENOUGH = 25
        private const val SAMPLES = 16
        private const val LISTED = 40
        private val SINCE = DateTimeFormatter.ofPattern("MMM d HH:mm")

        /** The camera can date the files of one photo a little apart, as it writes them one after the other. */
        private const val SAME_SHOT_MS = 60_000L

        /**
         * Which of [files] to copy, the oldest first: no videos, a RAW only if there is no JPEG or HEIF
         * of the same shot, and a photo saved to both cards once.
         */
        fun toCopy(files: List<CameraPhoto>): List<CameraPhoto> {
            val photos = files.filter { MediaTypes.of(it.name)?.kind == MediaTypes.Kind.IMAGE }
            val (raws, pictures) = photos.partition { it.name.endsWith(".NEF", ignoreCase = true) }
            val shots = pictures.groupBy { it.shot }
            val alone = raws.filter { raw ->
                shots[raw.shot].orEmpty().none { abs(it.takenAt - raw.takenAt) <= SAME_SHOT_MS }
            }
            return (pictures + alone)
                .groupBy { it.name.uppercase() }.values.flatMap(::withoutCopies)
                .sortedWith(compareBy({ it.takenAt }, { it.name }))
        }

        /** Leaves out what is also on the other card. [sameName] can hold different photos too, as names are used again. */
        private fun withoutCopies(sameName: List<CameraPhoto>): List<CameraPhoto> {
            val kept = mutableListOf<CameraPhoto>()
            for (photo in sameName.sortedBy { it.takenAt }) {
                if (kept.none { photo.takenAt - it.takenAt <= SAME_SHOT_MS }) kept += photo
            }
            return kept
        }

        private val CameraPhoto.shot get() = name.uppercase().substringBeforeLast('.')
    }
}
