package com.hackeresq.photobridge

import com.hackeresq.photobridge.remote.PastState
import com.hackeresq.photobridge.remote.PastState.Step

/** What the past photos screen says under the choice of time. */
data class PastText(val title: String, val detail: String) {
    companion object {
        /** [folder] is where photos are saved, and [size] formats a number of bytes. */
        fun of(state: PastState, bridge: UiState, ftp: Boolean, folder: String, size: (Long) -> String): PastText {
            val found = state.found
            return when {
                state.step == Step.DONE -> done(state, bridge, folder)
                state.step == Step.COPYING -> PastText(
                    "${state.finished} of ${count(state.total)}",
                    when {
                        !bridge.cameraConnected ->
                            "${HomeText.receiving(bridge).removeSuffix(".")}. This continues once the camera is back."
                        bridge.receiving -> "You can leave this screen or the app. New photos you take still arrive."
                        else -> "You can leave this screen or the app. It disconnects from the camera when this is done."
                    },
                )
                !bridge.running || !bridge.direct -> if (ftp) {
                    PastText(
                        "Not over FTP",
                        "With FTP only the camera can send photos, the app cannot ask for them. So this uses the " +
                            "Smart device connection, and FTP stops while it runs.",
                    )
                } else {
                    PastText("Not connected", "Connect to see which photos there are. It disconnects again when you leave this screen.")
                }
                !bridge.cameraConnected -> PastText("Getting connected", HomeText.receiving(bridge))
                state.problem != null -> PastText("Could not look for photos", state.problem)
                found == null -> PastText(
                    "Looking for photos",
                    if (state.checked == 0) "The newest first" else "Checked ${state.checked} files so far",
                )
                found.unreadable > 0 && found.photos.isEmpty() -> PastText(
                    "No photos found",
                    "But the camera gave no answer about ${files(found.unreadable)}, so there may be some.",
                )
                found.photos.isNotEmpty() -> PastText(
                    "${count(found.photos.size)} to get",
                    "About ${size(found.bytes)}." + when (found.skipped) {
                        0 -> ""
                        1 -> " 1 more from this time is already on your phone and will be skipped."
                        else -> " ${found.skipped} more from this time are already on your phone and will be skipped."
                    } + if (found.unreadable == 0) "" else " The camera gave no answer about ${files(found.unreadable)}.",
                )
                found.skipped > 0 -> PastText("Nothing new", "Everything from this time is already on your phone.")
                else -> PastText("No photos from this time", "This goes by the date and time on the camera's clock.")
            }
        }

        private fun done(state: PastState, bridge: UiState, folder: String) = PastText(
            "${count(state.saved)} saved",
            when (state.failed) {
                0 -> "In $folder, with the photos you receive while shooting."
                1 -> "1 could not be copied. It is still on the memory card."
                else -> "${state.failed} could not be copied. They are still on the memory card."
            } + if (bridge.receiving) "" else " Receive photos is off, so new photos stay on the camera.",
        )

        private fun files(count: Int) = if (count == 1) "1 file" else "$count files"

        /** For the home screen, or null if nothing is going on. */
        fun home(state: PastState): String? = when (state.step) {
            Step.CHOOSING -> null
            Step.COPYING -> "${state.finished} of ${count(state.total)} copied"
            Step.DONE -> "${count(state.saved)} saved"
        }

        fun count(photos: Int) = if (photos == 1) "1 photo" else "$photos photos"
    }
}
