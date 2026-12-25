package com.hackeresq.photobridge.remote

import com.hackeresq.photobridge.ftp.MediaTypes
import kotlin.math.abs

/**
 * Finds photos by when they were taken. The camera only tells that for one file at a time, so this starts
 * with the newest and remembers what it has seen. [look] returns null for folders and unreadable files.
 */
class PastFinder(private val filesByCard: () -> List<IntArray>, private val look: (Int) -> CameraPhoto?) {
    private val known = HashMap<Int, CameraPhoto?>()

    /** Returns null if [keepGoing] ended it. That is called with the number of files looked at so far. */
    fun find(since: Long, keepGoing: (Int) -> Boolean): List<CameraPhoto>? {
        val found = mutableListOf<CameraPhoto>()
        var checked = 0
        for (files in filesByCard()) {
            // The camera numbers its files in the order they are saved.
            val newestFirst = files.sortedByDescending { it.toUInt() }
            var older = 0
            for ((index, handle) in newestFirst.withIndex()) {
                if (!keepGoing(checked++)) return null
                val photo = details(handle) ?: continue
                if (photo.takenAt == 0L) continue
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
        if (handle !in known) known[handle] = look(handle)
        return known[handle]
    }

    private fun sample(files: List<Int>) = files.filterIndexed { index, _ -> index % (files.size / SAMPLES + 1) == 0 }

    companion object {
        private const val ENOUGH = 25
        private const val SAMPLES = 16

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
