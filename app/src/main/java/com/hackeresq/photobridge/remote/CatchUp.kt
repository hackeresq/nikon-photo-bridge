package com.hackeresq.photobridge.remote

/** Works out which photos were taken while the phone was not connected. */
class CatchUp {
    private var known: Set<Int>? = null

    /**
     * Compares what is on the camera now with the last time. The first time there is nothing to
     * compare with, so photos from before the bridge was started are left alone.
     */
    fun missed(current: IntArray): List<Int> {
        val before = known ?: return emptyList()
        // With another card in the camera everything looks new. Do not copy a whole card for that.
        if (before.count(current.toHashSet()::contains) * 2 < before.size) return emptyList()
        return current.filterNot(before::contains).sortedBy { it.toUInt() }
    }

    /** Call once everything in [current] has been dealt with. */
    fun settle(current: IntArray) {
        // An empty answer may be a failed one, and would make the whole card look new next time.
        if (current.isNotEmpty()) known = current.toHashSet()
    }
}
