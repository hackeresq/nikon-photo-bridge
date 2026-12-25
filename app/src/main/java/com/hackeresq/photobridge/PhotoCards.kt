package com.hackeresq.photobridge

import android.content.Context
import android.net.Uri
import android.text.format.Formatter
import android.view.View
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.hackeresq.photobridge.databinding.PhotoCardsBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Shows the latest photo, also while it is arriving, with the ones before it. Create it in onViewCreated. */
class PhotoCards(private val fragment: Fragment, private val binding: PhotoCardsBinding) {
    private var saved: List<ReceivedPhoto> = emptyList()
    private var shown: List<ReceivedPhoto> = emptyList()
    private var showingPartial = false
    private val recentViews = with(binding) { listOf(recent1, recent2, recent3, recent4) }

    /** As of the last [show]. */
    val isEmpty: Boolean get() = shown.isEmpty() && BridgeState.state.value.uploading == null

    init {
        binding.lastImage.setOnClickListener { withPhoto(0, PhotoActions::open) }
        binding.share.setOnClickListener { withPhoto(0, PhotoActions::share) }
        recentViews.forEachIndexed { index, image ->
            image.setOnClickListener { withPhoto(index + 1, PhotoActions::open) }
        }
    }

    /** Calls [render], which has to call [show], whenever there is a new photo. */
    suspend fun follow(render: () -> Unit): Unit = coroutineScope {
        launch {
            BridgeState.state.map { it.lastUri }.distinctUntilChanged().conflate().collect {
                saved = RecentPhotos.load(fragment.requireContext(), PHOTOS)
                render()
            }
        }
        launch { showIncomingPhoto() }
    }

    private fun withPhoto(index: Int, action: (Context, Uri) -> Boolean) {
        val receiving = BridgeState.state.value.uploading != null
        if (index == 0 && receiving) return // the picture shown is still arriving
        val photo = shown.getOrNull(if (receiving) index - 1 else index) ?: return
        val context = fragment.requireContext()
        if (!action(context, photo.uri)) Toast.makeText(context, R.string.no_photo_app, Toast.LENGTH_LONG).show()
    }

    fun show(state: UiState) = with(binding) {
        val context = fragment.requireContext()
        val scope = fragment.viewLifecycleOwner.lifecycleScope
        val latest = state.lastUri?.let { uri ->
            saved.firstOrNull { it.uri == uri } ?: ReceivedPhoto(uri, state.lastName.orEmpty(), System.currentTimeMillis())
        }
        // An upload is written straight into the gallery, so it can be listed before it is complete.
        shown = (listOfNotNull(latest) + saved).distinctBy { it.uri }.filter { it.name != state.uploading?.name }
        val incoming = state.uploading

        lastName.text = incoming?.name ?: shown.firstOrNull()?.name
        lastDetail.text = if (incoming != null) {
            Formatter.formatShortFileSize(context, state.uploadedBytes)
        } else {
            shown.firstOrNull()?.time(context)
        }
        share.isVisible = incoming == null
        if (incoming == null) {
            // The transfer may have ended without a new photo, so go back to the last complete one.
            if (showingPartial) lastImage.tag = null
            showingPartial = false
            shown.firstOrNull()?.let { RecentPhotos.show(lastImage, it.uri, LARGE, scope) }
        }

        val earlier = if (incoming != null) shown else shown.drop(1)
        recent.isVisible = earlier.isNotEmpty()
        recentViews.forEachIndexed { index, image ->
            val photo = earlier.getOrNull(index)
            // Keeps its place, so that a few photos are not stretched across the row.
            image.visibility = if (photo == null) View.INVISIBLE else View.VISIBLE
            photo?.let { RecentPhotos.show(image, it.uri, RecentPhotos.SMALL, scope) }
        }
    }

    /** Redraws the photo being received as more of it arrives. */
    private suspend fun showIncomingPhoto() {
        BridgeState.state
            .map { it.uploading to it.uploadedBytes }
            .distinctUntilChanged()
            .conflate()
            .collect { (file, bytes) ->
                if (file == null || bytes == 0L) return@collect
                val bitmap = if (PartialImage.isSupported(file)) {
                    withContext(Dispatchers.IO) { PartialImage.decode(file) } ?: return@collect
                } else {
                    null
                }
                if (BridgeState.state.value.uploading == file) {
                    showingPartial = true
                    binding.lastImage.tag = file // a thumbnail that is still loading no longer belongs here
                    binding.lastImage.setImageBitmap(bitmap)
                }
            }
    }

    private companion object {
        const val PHOTOS = 6 // one large, four small, and one that may still be arriving
        const val LARGE = 1200
    }
}
