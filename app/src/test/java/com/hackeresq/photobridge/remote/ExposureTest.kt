package com.hackeresq.photobridge.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExposureTest {
    @Test
    fun writesValuesAsPhotographersDo() {
        val shutter = listOf("1/250", "10/2500", "10/25", "13/10", "30", "10/10").map(ExposureSetting.SHUTTER::format)
        assertEquals(listOf("1/250", "1/250", "0.4\"", "1.3\"", "30\"", "1\""), shutter)
        val compensation = listOf("0", "0.333", "-1.667", "5").map(ExposureSetting.COMPENSATION::format)
        assertEquals(listOf("0", "+0.3", "-1.7", "+5.0"), compensation)
        assertEquals("f/2.8", ExposureSetting.APERTURE.format("f/2.8"))
        assertEquals("unknown values stay as they are", "Bulb", ExposureSetting.SHUTTER.format("Bulb"))
    }

    @Test
    fun offersOnlyWhatCanBeUsed() {
        val free = ExposureValue.from("shutterspeed2", listOf("1/250", "1", "Bulb", "Time", "1/125", "1/250"))
        assertEquals(listOf("1/125", "1/250"), free.choices)
        assertTrue(ExposureValue.from("f-number", listOf("f/4", "0", "f/4", "f/5.6")).choices.isEmpty())
    }
}
