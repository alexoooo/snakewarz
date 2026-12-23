package ao.snakewarz.bots.search.net

import ao.snakewarz.core.random.SplitMix64

/**
 * [FloatNet]'s zoomed-out shape in small integers: eight-bit weights, sixteen-bit planes, a
 * thirty-two-bit running sum and a shift back down.
 *
 * It exists to answer one question, whether integers are cheaper here, and the convolution is where
 * all of the arithmetic is. So it runs the shape's 3x3 layers and residual sums at their real sizes
 * and leaves out the two resampling steps, which are under a twentieth of the multiply-adds.
 */
internal class IntNet(private val shape: ConvShape, private val rows: Int, private val cols: Int) {
    private val rng = SplitMix64(WEIGHT_SEED)
    private val plane = (cols + 2) * (rows + 2)
    private val coarseRows = rows / ConvShape.ZOOM
    private val coarseCols = cols / ConvShape.ZOOM
    private val coarsePlane = (coarseCols + 2) * (coarseRows + 2)

    val input = ShortArray(ConvShape.INPUTS * plane)

    private val sums = IntArray(plane)
    private val fine = ShortArray(shape.width * plane)
    private val first = ShortArray(shape.width * plane)
    private val second = ShortArray(shape.width * plane)
    private val coarse = ShortArray(shape.coarseWidth * coarsePlane) { rng.nextInt(ONE).toShort() }
    private val coarseFirst = ShortArray(shape.coarseWidth * coarsePlane)
    private val coarseSecond = ShortArray(shape.coarseWidth * coarsePlane)

    private val stem = weights(ConvShape.INPUTS, shape.width)
    private val fineWeights = Array(2 * shape.fineBlocks) { weights(shape.width, shape.width) }
    private val coarseWeights = Array(2 * shape.coarseBlocks) { weights(shape.coarseWidth, shape.coarseWidth) }
    private val fuse = weights(shape.width, shape.width)

    fun forward(): Int {
        convolve(input, ConvShape.INPUTS, fine, shape.width, stem, rows, cols)
        blocks(fine, first, second, shape.width, fineWeights, rows, cols)
        blocks(coarse, coarseFirst, coarseSecond, shape.coarseWidth, coarseWeights, coarseRows, coarseCols)
        convolve(fine, shape.width, first, shape.width, fuse, rows, cols)
        var answer = 0
        for (value in first) {
            answer += value
        }
        return answer + coarse[coarseCols + 3]
    }

    private fun blocks(
        x: ShortArray,
        a: ShortArray,
        b: ShortArray,
        width: Int,
        weights: Array<ByteArray>,
        rows: Int,
        cols: Int,
    ) {
        var layer = 0
        while (layer < weights.size) {
            convolve(x, width, a, width, weights[layer], rows, cols)
            convolve(a, width, b, width, weights[layer + 1], rows, cols)
            for (i in x.indices) {
                val sum = x[i] + b[i]
                x[i] = (if (sum > CEILING) CEILING else sum).toShort()
            }
            layer += 2
        }
    }

    private fun convolve(
        from: ShortArray,
        fromWidth: Int,
        into: ShortArray,
        intoWidth: Int,
        weights: ByteArray,
        rows: Int,
        cols: Int,
    ) {
        val s = cols + 2
        val size = s * (rows + 2)
        var w = 0
        for (o in 0 until intoWidth) {
            sums.fill(0, 0, size)
            for (i in 0 until fromWidth) {
                val w0 = weights[w].toInt()
                val w1 = weights[w + 1].toInt()
                val w2 = weights[w + 2].toInt()
                val w3 = weights[w + 3].toInt()
                val w4 = weights[w + 4].toInt()
                val w5 = weights[w + 5].toInt()
                val w6 = weights[w + 6].toInt()
                val w7 = weights[w + 7].toInt()
                val w8 = weights[w + 8].toInt()
                w += 9
                val shift = i * size
                for (row in 1..rows) {
                    var at = row * s + 1
                    val stop = at + cols
                    while (at < stop) {
                        val p = at + shift
                        sums[at] = sums[at] +
                            w0 * from[p - s - 1] + w1 * from[p - s] + w2 * from[p - s + 1] +
                            w3 * from[p - 1] + w4 * from[p] + w5 * from[p + 1] +
                            w6 * from[p + s - 1] + w7 * from[p + s] + w8 * from[p + s + 1]
                        at++
                    }
                }
            }
            for (at in 0 until size) {
                val scaled = sums[at] shr SHIFT
                into[o * size + at] = (
                    if (scaled < 0) {
                        0
                    } else if (scaled > CEILING) {
                        CEILING
                    } else {
                        scaled
                    }
                    ).toShort()
            }
        }
    }

    private fun weights(from: Int, into: Int): ByteArray =
        ByteArray(from * into * 9) { (rng.nextInt(255) - 127).toByte() }

    companion object {
        /** What a plane holding `1.0` stores. */
        const val ONE = 256

        private const val SHIFT = 9
        private const val CEILING = 32_767
        private const val WEIGHT_SEED = 0x5EEDL
    }
}
