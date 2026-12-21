package dev.clonelab.app.multiview

import dev.clonelab.app.model.CloneId
import dev.clonelab.app.model.CloneRecord
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiViewGeometryTest {

    @Test
    fun twoTilesAreTopAndBottomHalvesWithTheGapBetween() {
        val tiles = MultiViewGeometry.tiles(2, 720, 1501, gap = 1)
        assertEquals(listOf(TileRect(0, 0, 720, 750), TileRect(0, 751, 720, 750)), tiles)
    }

    @Test
    fun fourTilesAreA2x2GridCoveringTheArea() {
        val tiles = MultiViewGeometry.tiles(4, 721, 1601, gap = 1)
        assertEquals(
            listOf(
                TileRect(0, 0, 360, 800),
                TileRect(361, 0, 360, 800),
                TileRect(0, 801, 360, 800),
                TileRect(361, 801, 360, 800),
            ),
            tiles,
        )
    }

    @Test
    fun threeTilesFillTheGridRowByRow() {
        val tiles = MultiViewGeometry.tiles(3, 720, 1600, gap = 0)
        assertEquals(3, tiles.size)
        assertEquals(TileRect(0, 800, 360, 800), tiles[2])
    }

    @Test(expected = IllegalArgumentException::class)
    fun oneTileIsRefused() {
        MultiViewGeometry.tiles(1, 720, 1600, gap = 0)
    }

    @Test
    fun displayHasThePhoneWidthAndTheTileShapeAtPhoneDensity() {
        // A quarter tile of a 720 px wide screen: twice its size, so the clone lays out as on the phone.
        val spec = MultiViewGeometry.displayFor(TileRect(0, 0, 360, 772), screenWidth = 720, densityDpi = 280)
        assertEquals(DisplaySpec(720, 1544, 280), spec)
    }

    @Test
    fun displaySizesAreEven() {
        val spec = MultiViewGeometry.displayFor(TileRect(0, 0, 359, 771), screenWidth = 721, densityDpi = 280)
        assertEquals(0, spec.width % 2)
        assertEquals(0, spec.height % 2)
    }

    @Test
    fun pointsScaleFromTileToDisplay() {
        val (x, y) = MultiViewGeometry.toDisplay(180f, 386f, 360, 772, DisplaySpec(720, 1544, 280))
        assertEquals(360f, x, 0.001f)
        assertEquals(772f, y, 0.001f)
    }

    @Test
    fun pickerOpensWithTwoToFourClones() {
        assertFalse(MultiViewPicker.canOpen(1))
        assertTrue(MultiViewPicker.canOpen(2))
        assertTrue(MultiViewPicker.canOpen(4))
        assertFalse(MultiViewPicker.canOpen(5))
    }

    @Test
    fun pickerChecksTheClonesOfTheRunningMultiView() {
        fun record(pkg: String, order: Int) =
            CloneRecord(id = CloneId(pkg, 0), appLabel = pkg, sortOrder = order, createdAt = 1L)
        val records = listOf(record("a", 0), record("b", 1), record("c", 2))
        assertArrayEquals(
            booleanArrayOf(false, true, true),
            MultiViewPicker.initialChecks(records, listOf(CloneId("c", 0), CloneId("b", 0))),
        )
    }

    @Test
    fun onlyEngineStubTasksCountAsClones() {
        assertTrue(CloneTasks.isClone("top.niunaijun.blackbox.proxy.ProxyActivity\$P0"))
        assertFalse(CloneTasks.isClone("dev.clonelab.app.multiview.DisplayAnchorActivity"))
        assertFalse(CloneTasks.isClone(null))
    }

    @Test
    fun moreThanTwoClonesWarnBelowSixGigabytes() {
        val gb = 1024L * 1024 * 1024
        assertFalse(MultiViewPicker.memoryTight(4 * gb, 2))
        assertTrue(MultiViewPicker.memoryTight(4 * gb, 3))
        assertFalse(MultiViewPicker.memoryTight(8 * gb, 4))
        assertFalse(MultiViewPicker.memoryTight(0, 4)) // unknown: no warning
    }
}
