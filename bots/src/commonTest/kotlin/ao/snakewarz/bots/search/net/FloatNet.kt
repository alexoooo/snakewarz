package ao.snakewarz.bots.search.net

import ao.snakewarz.core.random.SplitMix64
import kotlin.math.abs

/**
 * A forward pass in `Float`, over random weights — real work at the real shape, and no opinion about snakes.
 *
 * Planes carry a one-square border of zeros, so a 3x3 window never needs an edge test and the inner
 * loop is nine loads, nine multiply-adds and a store. Everything is allocated in the constructor.
 *
 * Only `+` and `*` are used, which IEEE-754 pins to the bit, so a float network would satisfy SW-02
 * as it stands. Integers are not needed for portability, only if they turn out cheaper.
 */
internal class FloatNet(
    private val shape: ConvShape,
    private val rows: Int,
    private val cols: Int,
    /** Whether the head also predicts and counts the squares each snake will still fill, as P2 found it needs. */
    private val counting: Boolean = false,
) {
    private val rng = SplitMix64(WEIGHT_SEED)
    private val stride = cols + 2
    private val plane = stride * (rows + 2)
    private val coarseRows = rows / ConvShape.ZOOM
    private val coarseCols = cols / ConvShape.ZOOM
    private val coarseStride = coarseCols + 2
    private val coarsePlane = coarseStride * (coarseRows + 2)

    /** What a caller fills before [forward], [ConvShape.INPUTS] bordered planes end to end. */
    val input = FloatArray(ConvShape.INPUTS * plane)

    private val fine = FloatArray(shape.width * plane)
    private val first = FloatArray(shape.width * plane)
    private val second = FloatArray(shape.width * plane)
    private val coarse = FloatArray(shape.coarseWidth * coarsePlane)
    private val coarseFirst = FloatArray(shape.coarseWidth * coarsePlane)
    private val coarseSecond = FloatArray(shape.coarseWidth * coarsePlane)

    private val stem = weights(ConvShape.INPUTS, shape.width)
    private val fineWeights = Array(2 * shape.fineBlocks) { weights(shape.width, shape.width) }
    private val shrink = uniform(shape.width * shape.coarseWidth * ConvShape.ZOOM * ConvShape.ZOOM, shape.width * 16)
    private val coarseWeights = Array(2 * shape.coarseBlocks) { weights(shape.coarseWidth, shape.coarseWidth) }
    private val grow = uniform(shape.coarseWidth * shape.width, shape.coarseWidth)
    private val fuse = weights(shape.width, shape.width)
    private val head = uniform(shape.width, shape.width)
    private val fills = uniform(2 * shape.width, shape.width)
    private val expected = FloatArray(plane)
    private val summary = FloatArray(3 * shape.width + COUNTS)
    private val mix = uniform(HIDDEN * summary.size, summary.size)

    /** One position in, one number out. */
    fun forward(): Float {
        convolve(input, ConvShape.INPUTS, fine, shape.width, stem, rows, cols)
        rectify(fine)
        blocks(fine, first, second, shape.width, fineWeights, rows, cols)

        if (shape.zoomed) {
            shrinkInto()
            rectify(coarse)
            blocks(coarse, coarseFirst, coarseSecond, shape.coarseWidth, coarseWeights, coarseRows, coarseCols)
            growOnto()
            convolve(fine, shape.width, first, shape.width, fuse, rows, cols)
            rectify(first)
            return if (counting) count(first) else average(first)
        }
        return if (counting) count(fine) else average(fine)
    }

    private fun blocks(
        x: FloatArray,
        a: FloatArray,
        b: FloatArray,
        width: Int,
        weights: Array<FloatArray>,
        rows: Int,
        cols: Int,
    ) {
        var layer = 0
        while (layer < weights.size) {
            convolve(x, width, a, width, weights[layer], rows, cols)
            rectify(a)
            convolve(a, width, b, width, weights[layer + 1], rows, cols)
            for (i in x.indices) {
                val sum = x[i] + b[i]
                x[i] = if (sum > 0f) sum else 0f
            }
            layer += 2
        }
    }

    /** Adds each input plane's nine-weight window into each output plane, one pair of planes at a time. */
    private fun convolve(
        from: FloatArray,
        fromWidth: Int,
        into: FloatArray,
        intoWidth: Int,
        weights: FloatArray,
        rows: Int,
        cols: Int,
    ) {
        val s = cols + 2
        val size = s * (rows + 2)
        into.fill(0f)
        var w = 0
        for (o in 0 until intoWidth) {
            for (i in 0 until fromWidth) {
                val w0 = weights[w]
                val w1 = weights[w + 1]
                val w2 = weights[w + 2]
                val w3 = weights[w + 3]
                val w4 = weights[w + 4]
                val w5 = weights[w + 5]
                val w6 = weights[w + 6]
                val w7 = weights[w + 7]
                val w8 = weights[w + 8]
                w += 9
                val shift = (i - o) * size
                for (row in 1..rows) {
                    var at = o * size + row * s + 1
                    val stop = at + cols
                    while (at < stop) {
                        val p = at + shift
                        into[at] = into[at] +
                            w0 * from[p - s - 1] + w1 * from[p - s] + w2 * from[p - s + 1] +
                            w3 * from[p - 1] + w4 * from[p] + w5 * from[p + 1] +
                            w6 * from[p + s - 1] + w7 * from[p + s] + w8 * from[p + s + 1]
                        at++
                    }
                }
            }
        }
    }

    private fun shrinkInto() {
        var w = 0
        for (o in 0 until shape.coarseWidth) {
            for (row in 0 until coarseRows) {
                for (col in 0 until coarseCols) {
                    var sum = 0f
                    var at = w
                    for (i in 0 until shape.width) {
                        for (r in 0 until ConvShape.ZOOM) {
                            val p = i * plane + (row * ConvShape.ZOOM + r + 1) * stride + col * ConvShape.ZOOM + 1
                            sum += shrink[at] * fine[p] + shrink[at + 1] * fine[p + 1] +
                                shrink[at + 2] * fine[p + 2] + shrink[at + 3] * fine[p + 3]
                            at += ConvShape.ZOOM
                        }
                    }
                    coarse[o * coarsePlane + (row + 1) * coarseStride + col + 1] = sum
                }
            }
            w += shape.width * ConvShape.ZOOM * ConvShape.ZOOM
        }
    }

    /** Mixes the coarse planes down to [ConvShape.width] and adds each result to the sixteen squares it covers. */
    private fun growOnto() {
        for (o in 0 until shape.width) {
            for (row in 0 until coarseRows) {
                for (col in 0 until coarseCols) {
                    var sum = 0f
                    val at = (row + 1) * coarseStride + col + 1
                    for (i in 0 until shape.coarseWidth) {
                        sum += grow[o * shape.coarseWidth + i] * coarse[i * coarsePlane + at]
                    }
                    for (r in 0 until ConvShape.ZOOM) {
                        val p = o * plane + (row * ConvShape.ZOOM + r + 1) * stride + col * ConvShape.ZOOM + 1
                        fine[p] += sum
                        fine[p + 1] += sum
                        fine[p + 2] += sum
                        fine[p + 3] += sum
                    }
                }
            }
        }
    }

    private fun rectify(planes: FloatArray) {
        for (i in planes.indices) {
            if (planes[i] < 0f) {
                planes[i] = 0f
            }
        }
    }

    private fun average(planes: FloatArray): Float {
        var answer = 0f
        for (c in 0 until shape.width) {
            var sum = 0f
            for (i in c * plane until (c + 1) * plane) {
                sum += planes[i]
            }
            answer += head[c] * (sum / (rows * cols))
        }
        return answer
    }

    /**
     * The head P2 settled on: the averages, what stands at the two heads, and how many squares each
     * snake is predicted still to fill, through one small hidden layer.
     */
    private fun count(planes: FloatArray): Float {
        var margin = 0f
        for (slot in 0 until 2) {
            expected.fill(0f)
            for (c in 0 until shape.width) {
                val weight = fills[slot * shape.width + c]
                for (i in 0 until plane) {
                    expected[i] = expected[i] + weight * planes[c * plane + i]
                }
            }
            var total = 0f
            for (i in 0 until plane) {
                val x = expected[i]
                total += 0.5f + 0.5f * x / (1f + abs(x))
            }
            summary[3 * shape.width + slot] = total / (rows * cols)
            margin += if (slot == 0) total else -total
        }
        summary[3 * shape.width + 2] = margin / (rows + cols)
        summary[3 * shape.width + 3] = margin / (8f + abs(margin))
        summary[3 * shape.width + 4] = margin / (64f + abs(margin))

        for (c in 0 until shape.width) {
            var sum = 0f
            for (i in c * plane until (c + 1) * plane) {
                sum += planes[i]
            }
            summary[c] = sum / (rows * cols)
            summary[shape.width + c] = planes[c * plane + stride + 1]
            summary[2 * shape.width + c] = planes[(c + 1) * plane - stride - 2]
        }

        var answer = 0f
        for (unit in 0 until HIDDEN) {
            var sum = 0f
            for (i in summary.indices) {
                sum += mix[unit * summary.size + i] * summary[i]
            }
            answer += if (sum > 0f) sum else 0f
        }
        return answer
    }

    private fun weights(from: Int, into: Int): FloatArray = uniform(from * into * 9, from * 9)

    /** Small enough that twelve residual layers neither blow up nor decay into slow denormals. */
    private fun uniform(count: Int, fanIn: Int): FloatArray =
        FloatArray(count) { (rng.nextInt(2_001) - 1_000) / 1_000f / fanIn.coerceAtLeast(1) }

    private companion object {
        const val WEIGHT_SEED = 0x5EEDL
        const val HIDDEN = 32
        const val COUNTS = 5
    }
}
