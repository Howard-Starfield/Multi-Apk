package dev.clonelab.app.multiview

/** A rectangle in pixels: left, top, width, height. */
data class TileRect(val left: Int, val top: Int, val width: Int, val height: Int)

/** Size of a tile's private display, in pixels, with its density. */
data class DisplaySpec(val width: Int, val height: Int, val densityDpi: Int)

/** Pure layout maths for multi-view. No Android types so it is unit-testable. */
object MultiViewGeometry {
    const val MIN_TILES = 2
    const val MAX_TILES = 4

    /** 2 tiles: top and bottom halves. 3 or 4: a 2x2 grid filled row by row. [gap] is between tiles. */
    fun tiles(count: Int, width: Int, height: Int, gap: Int): List<TileRect> {
        require(count in MIN_TILES..MAX_TILES) { "count $count" }
        return if (count == 2) {
            val h = (height - gap) / 2
            listOf(TileRect(0, 0, width, h), TileRect(0, h + gap, width, height - h - gap))
        } else {
            val w = (width - gap) / 2
            val h = (height - gap) / 2
            val w2 = width - w - gap
            val h2 = height - h - gap
            listOf(
                TileRect(0, 0, w, h),
                TileRect(w + gap, 0, w2, h),
                TileRect(0, h + gap, w, h2),
                TileRect(w + gap, h + gap, w2, h2),
            ).take(count)
        }
    }

    /**
     * The display behind a tile. Its width is the phone's width and it keeps the tile's shape, at the phone's
     * density, so the clone lays out exactly as on a phone of that shape; the tile shows it scaled down.
     * Sizes are kept even (some encoders dislike odd sizes) and at least 2.
     */
    fun displayFor(tile: TileRect, screenWidth: Int, densityDpi: Int): DisplaySpec {
        val scale = screenWidth.toDouble() / tile.width.coerceAtLeast(1)
        val w = even(screenWidth)
        val h = even((tile.height * scale).toInt())
        return DisplaySpec(w, h, densityDpi)
    }

    /** Maps a point in a view of [viewW]x[viewH] to the display of [display]'s size. */
    fun toDisplay(x: Float, y: Float, viewW: Int, viewH: Int, display: DisplaySpec): Pair<Float, Float> {
        val sx = display.width.toFloat() / viewW.coerceAtLeast(1)
        val sy = display.height.toFloat() / viewH.coerceAtLeast(1)
        return x * sx to y * sy
    }

    private fun even(v: Int): Int = (v - v % 2).coerceAtLeast(2)
}
