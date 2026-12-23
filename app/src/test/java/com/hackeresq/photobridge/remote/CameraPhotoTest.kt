package com.hackeresq.photobridge.remote

import org.junit.Assert.assertEquals
import org.junit.Test

class CameraPhotoTest {
    private fun photo(name: String) = CameraPhoto("/store_00010001/DCIM/100NZ5_2", name)

    @Test
    fun copiesOnlyTheJpegOfARawPlusJpegShot() {
        val shot = listOf(photo("DSC_0001.NEF"), photo("DSC_0001.JPG"))
        assertEquals(listOf(photo("DSC_0001.JPG")), CameraPhoto.toCopy(shot))
    }

    @Test
    fun copiesTheRawWhenThereIsNothingElse() {
        assertEquals(listOf(photo("DSC_0002.nef")), CameraPhoto.toCopy(listOf(photo("DSC_0002.nef"))))
    }

    @Test
    fun ignoresAFileReportedTwice() {
        assertEquals(1, CameraPhoto.toCopy(listOf(photo("DSC_0003.JPG"), photo("DSC_0003.JPG"))).size)
    }
}
