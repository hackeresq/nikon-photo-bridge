package com.hackeresq.photobridge.remote

/**
 * Notices a camera that still answers but no longer reports new photos. A Z5II that is switched off and
 * soon on again can keep its Wi-Fi and the connection, and then only a new connection helps.
 */
class SilenceCheck {
    private var refusals = 0
    private var files: Int? = null
    private var reported = false
    private var suspicious = false

    /** The camera refused to say whether there are new photos, which it does while it switches off. */
    fun refused() {
        refusals++
    }

    /** The app took a photo itself, which the camera does not report as a new one. */
    fun tookPhoto() {
        reported = true
    }

    /** The camera answered. Returns whether it seems to have been switched off since the last time. */
    fun answered(newPhoto: Boolean): Boolean {
        if (newPhoto) reported = true
        return (refusals >= MIN_REFUSALS).also { refusals = 0 }
    }

    /**
     * Call now and then with the number of files on the camera. Returns whether there are new ones that
     * it has not reported. That takes two calls, as a report can still be on its way.
     */
    fun missedSome(count: Int): Boolean {
        val before = files
        if (before != null && count > before && !reported) {
            if (suspicious) return true
            suspicious = true
            return false
        }
        files = count
        reported = false
        suspicious = false
        return false
    }

    private companion object {
        const val MIN_REFUSALS = 2
    }
}
