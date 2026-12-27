package com.hackeresq.photobridge.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PastFinderTest {
    private var looked = 0

    /** Files 1 to [count], each taken a minute after the one before it. */
    private fun card(count: Int, first: Int = 1) = (first until first + count).associateWith {
        CameraPhoto("", "DSC_%04d.JPG".format(it), it, takenAt = it * MINUTE)
    }

    private fun find(since: Long, vararg cards: Map<Int, CameraPhoto?>): List<String> {
        val all = cards.fold(emptyMap<Int, CameraPhoto?>()) { a, b -> a + b }
        val finder = PastFinder({ cards.map { it.keys.toIntArray() } }) { looked++; all[it] }
        return finder.find(since) { true }!!.map { it.name }.sorted()
    }

    @Test
    fun stopsOnceThePhotosAreTooOld() {
        assertEquals(listOf("DSC_4998.JPG", "DSC_4999.JPG", "DSC_5000.JPG"), find(4_998 * MINUTE, card(5_000)))
        assertTrue("looked at $looked", looked < 60)
    }

    @Test
    fun looksOnBothCards() =
        assertEquals(listOf("DSC_0100.JPG", "DSC_1100.JPG"), find(100 * MINUTE, card(100), mapOf(1_100 to photo("DSC_1100.JPG", 200))))

    @Test
    fun goesOnWhenTheNumbersDoNotFollowTheDates() {
        val older = card(200, first = 1_000).mapValues { it.value.copy(takenAt = 1) }
        val found = find(1 * MINUTE, card(300) + older)
        assertEquals(300, found.size)
    }

    @Test
    fun skipsFoldersAndFilesWithoutADate() =
        assertEquals(listOf("DSC_0002.JPG"), find(1, mapOf(1 to null, 2 to photo("DSC_0002.JPG", 5), 3 to photo("DSC_0003.JPG", 0))))

    @Test
    fun remembersFilesForTheNextSearch() {
        val files = card(10)
        val finder = PastFinder({ listOf(files.keys.toIntArray()) }) { looked++; files[it] }
        assertNull("ended by the user", finder.find(0) { it < 5 })
        assertEquals(5, looked)
        assertEquals(10, finder.find(0) { true }!!.size)
        assertEquals(10, looked)
    }

    @Test
    fun saysWhichFilesItCouldNotRead() {
        val files = card(4)
        var busy = true
        val finder = PastFinder({ listOf(files.keys.toIntArray()) }) {
            looked++
            if (it == 3 && busy) throw GPhotoException("busy", GPhotoException.REFUSED) else files[it]
        }
        val found = finder.find(0) { true }!!
        assertEquals(3, found.size)
        assertEquals("tried twice", 5, looked)
        assertEquals(1, finder.unreadable)
        val report = finder.report(0, found.filter { it.handle > 1 }.sortedBy { it.handle }, found.filter { it.handle == 1 })
        assertTrue(report, "checked 4 files. To get: 2 (0002 0004). On the phone: 1 (0001). Unreadable: 1." in report)
        busy = false
        assertEquals("tries again", 4, finder.find(0) { true }!!.size)
        assertEquals(0, finder.unreadable)
    }

    @Test
    fun copiesTheOldestFirstAndNoRawWithAJpeg() {
        val files = listOf(
            photo("DSC_0003.JPG", 3), photo("DSC_0003.NEF", 3), photo("DSC_0003.JPG", 3), // RAW + JPEG, on two cards
            photo("DSC_0002.NEF", 2), photo("DSC_0004.MOV", 4), photo("DSC_0001.JPG", 1),
            photo("DSC_0001.NEF", 9), // another photo, after the numbers started again
        )
        assertEquals(
            listOf("DSC_0001.JPG", "DSC_0002.NEF", "DSC_0003.JPG", "DSC_0001.NEF"),
            PastFinder.toCopy(files).map { it.name },
        )
    }

    /** Seen on a Z5II: the same photo on both cards, a moment apart. */
    @Test
    fun copiesAPhotoOnBothCardsOnce() {
        val first = photo("DSC_1554.JPG", 5)
        val again = first.copy(handle = 2, takenAt = first.takenAt + 1_000)
        assertEquals(listOf(first), PastFinder.toCopy(listOf(again, first)))
    }

    private fun photo(name: String, minute: Int) = CameraPhoto("", name, takenAt = minute * MINUTE)

    private companion object {
        const val MINUTE = 60_000L
    }
}
