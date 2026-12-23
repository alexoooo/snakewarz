package ao.snakewarz.bots.search.net

/**
 * What a convolutional network is made of, without any weights — the thing `NetCostBenchmark` prices.
 *
 * Every shape here is fully convolutional, so one shape serves every board: a larger board is more
 * positions to scan and never more weights.
 *
 * [coarseWidth] of zero means there is no zoomed-out middle, which is the plain ResNet.
 */
internal class ConvShape(
    val label: String,
    val width: Int,
    val fineBlocks: Int,
    val coarseWidth: Int,
    val coarseBlocks: Int,
) {
    val zoomed: Boolean get() = coarseWidth > 0

    /** Multiply-adds in one forward pass over a padded [rows] by [cols] board, the arithmetic a price is read against. */
    fun multiplyAdds(rows: Int, cols: Int): Long {
        val fine = rows.toLong() * cols
        val coarse = fine / (ZOOM * ZOOM)
        var total = fine * KERNEL * INPUTS * width
        total += fine * KERNEL * width * width * 2 * fineBlocks
        if (zoomed) {
            total += fine * width * coarseWidth
            total += coarse * KERNEL * coarseWidth * coarseWidth * 2 * coarseBlocks
            total += coarse * coarseWidth * width
            total += fine * KERNEL * width * width
        }
        return total
    }

    override fun toString(): String = label

    companion object {
        /** Planes a position is encoded as: walls, bodies, heads, tails clearing, growth, first arrival. */
        const val INPUTS = 10

        /** How far one side shrinks in the zoomed-out middle. */
        const val ZOOM = 4

        private const val KERNEL = 9L

        val ZOOMED = ConvShape("zoomed", width = 16, fineBlocks = 2, coarseWidth = 32, coarseBlocks = 4)
        val HALF = ConvShape("half", width = 8, fineBlocks = 2, coarseWidth = 16, coarseBlocks = 4)
        val PLAIN = ConvShape("plain", width = 32, fineBlocks = 6, coarseWidth = 0, coarseBlocks = 0)
    }
}
