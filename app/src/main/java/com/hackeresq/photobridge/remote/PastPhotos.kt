package com.hackeresq.photobridge.remote

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/** How far back to look for photos. */
data class PastRange(val amount: Int, val unit: Unit, val today: Boolean = false) {
    enum class Unit(val chrono: ChronoUnit, val step: Int, val max: Int) {
        MINUTES(ChronoUnit.MINUTES, 5, 999),
        HOURS(ChronoUnit.HOURS, 1, 999),
        DAYS(ChronoUnit.DAYS, 1, 365),
    }

    fun start(now: ZonedDateTime): ZonedDateTime =
        if (today) now.with(LocalTime.MIN) else now.minus(amount.toLong(), unit.chrono)

    fun more() = of((amount / unit.step + 1) * unit.step, unit)
    fun less() = of((amount - 1) / unit.step * unit.step, unit)
    fun with(unit: Unit) = of(amount, unit)

    companion object {
        val TODAY = PastRange(1, Unit.DAYS, today = true)
        fun of(amount: Int, unit: Unit) = PastRange(amount.coerceIn(1, unit.max), unit)
    }
}

/**
 * What is on the camera from the chosen time. [skipped] more are already on the phone, and the camera
 * gave no answer about [unreadable] files.
 */
data class FoundPhotos(val photos: List<CameraPhoto>, val skipped: Int, val unreadable: Int = 0) {
    val bytes: Long get() = photos.sumOf { it.bytes }
}

data class PastState(
    val step: Step = Step.CHOOSING,
    val range: PastRange = PastRange(2, PastRange.Unit.HOURS),
    /** Null until the camera has been searched for [range]. */
    val found: FoundPhotos? = null,
    /** How many files the search has looked at. */
    val checked: Int = 0,
    /** Why the search failed. It is not repeated by itself. */
    val problem: String? = null,
    /** Still to be copied, the oldest first. */
    val queue: List<CameraPhoto> = emptyList(),
    val total: Int = 0,
    val failed: Int = 0,
) {
    enum class Step { CHOOSING, COPYING, DONE }

    val finished: Int get() = total - queue.size
    val saved: Int get() = finished - failed
}

/** Connects the past photos screen to the camera session, which does the work between new photos. */
object PastPhotos {
    private val _state = MutableStateFlow(PastState())
    val state: StateFlow<PastState> = _state

    @Volatile var screenOpen = false

    val copying: Boolean get() = state.value.step == PastState.Step.COPYING

    /** Whether the session has something to do for this. */
    val waiting: Boolean get() = copying || searching

    val searching: Boolean
        get() = state.value.let {
            screenOpen && it.step == PastState.Step.CHOOSING && it.found == null && it.problem == null
        }

    fun choose(range: PastRange) = _state.update {
        if (it.step != PastState.Step.CHOOSING || it.range == range) it else PastState(range = range)
    }

    /** Looks again, as there may be new photos or the time has moved on. */
    fun refresh() = _state.update { if (it.step == PastState.Step.CHOOSING) PastState(range = it.range) else it }

    fun start() = _state.update {
        val photos = it.found?.photos.orEmpty()
        if (it.step != PastState.Step.CHOOSING || photos.isEmpty()) return@update it
        PastState(PastState.Step.COPYING, it.range, queue = photos, total = photos.size)
    }

    /** Ends copying after the photo that is on its way, or leaves the page that says it is done. */
    fun stop() = _state.update { if (it.step == PastState.Step.CHOOSING) it else PastState(range = it.range) }

    // From here on for the session. The user may have changed the time or stopped in the meantime.

    fun checked(range: PastRange, count: Int) = updateSearch(range) { it.copy(checked = count) }

    fun found(range: PastRange, photos: FoundPhotos) = updateSearch(range) { it.copy(found = photos) }

    fun searchFailed(range: PastRange, problem: String?) = updateSearch(range) { it.copy(problem = problem.orEmpty()) }

    private fun updateSearch(range: PastRange, change: (PastState) -> PastState) = _state.update {
        if (it.step == PastState.Step.CHOOSING && it.range == range) change(it) else it
    }

    fun finished(photo: CameraPhoto, saved: Boolean) = _state.update {
        if (it.step != PastState.Step.COPYING || photo !in it.queue) return@update it
        val left = it.queue - photo
        it.copy(
            step = if (left.isEmpty()) PastState.Step.DONE else PastState.Step.COPYING,
            queue = left,
            failed = if (saved) it.failed else it.failed + 1,
        )
    }
}
