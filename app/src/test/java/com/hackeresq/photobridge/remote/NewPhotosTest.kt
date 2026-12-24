package com.hackeresq.photobridge.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NewPhotosTest {
    private val photos = NewPhotos()

    private fun photo(name: String, card: Int = 1) = CameraPhoto("/store_000${card}0001/DCIM/100NZ5_2", name)

    @Test
    fun copiesAJpegOnceEvenFromTwoCards() {
        val first = photo("DSC_0001.JPG")
        assertEquals(first, photos.added(first, 0))
        photos.copied(first)
        assertNull(photos.added(photo("DSC_0001.JPG", card = 2), 10))
    }

    @Test
    fun leavesOutTheRawWhenAJpegFollows() {
        assertNull(photos.added(photo("DSC_0002.NEF"), 0))
        photos.copied(photos.added(photo("DSC_0002.JPG"), 500)!!)
        assertEquals(emptyList<CameraPhoto>(), photos.rawsToCopy(10_000))
    }

    @Test
    fun copiesARawOnItsOwnAfterAMoment() {
        val raw = photo("DSC_0003.NEF")
        photos.added(raw, 0)
        assertEquals(emptyList<CameraPhoto>(), photos.rawsToCopy(1_000))
        assertEquals(listOf(raw), photos.rawsToCopy(2_500))
        assertEquals(emptyList<CameraPhoto>(), photos.rawsToCopy(5_000))
    }

    @Test
    fun leavesVideosOnTheCard() {
        assertNull(photos.added(photo("DSC_0004.MOV"), 0))
        assertEquals(emptyList<CameraPhoto>(), photos.rawsToCopy(10_000))
    }
}
