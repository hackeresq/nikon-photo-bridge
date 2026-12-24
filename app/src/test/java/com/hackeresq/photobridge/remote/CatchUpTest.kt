package com.hackeresq.photobridge.remote

import org.junit.Assert.assertEquals
import org.junit.Test

class CatchUpTest {
    private val catchUp = CatchUp()
    private val nothing = emptyList<Int>()

    @Test
    fun leavesOlderPhotosAlone() = assertEquals(nothing, catchUp.missed(intArrayOf(1, 2, 3)))

    @Test
    fun findsWhatWasTakenMeanwhileUntilItIsSettled() {
        catchUp.settle(intArrayOf(1, 2, 3))
        val now = intArrayOf(5, 1, 3, 4) // one was deleted on the camera
        assertEquals(listOf(4, 5), catchUp.missed(now))
        assertEquals("the connection dropped before they were copied", listOf(4, 5), catchUp.missed(now))
        catchUp.settle(now)
        assertEquals(nothing, catchUp.missed(now))
    }

    @Test
    fun doesNotCopyAWholeOtherCard() {
        catchUp.settle(intArrayOf(1, 2, 3))
        assertEquals(nothing, catchUp.missed(intArrayOf(11, 12, 13, 14)))
    }

    @Test
    fun ignoresAFailedAnswer() {
        catchUp.settle(intArrayOf(1, 2, 3))
        assertEquals(nothing, catchUp.missed(intArrayOf()))
        catchUp.settle(intArrayOf())
        assertEquals(listOf(4), catchUp.missed(intArrayOf(1, 2, 3, 4)))
    }
}
