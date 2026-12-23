package ao.snakewarz.bots.search.net

import ao.snakewarz.bots.search.puct.portableExp
import ao.snakewarz.core.grid.Grid
import ao.snakewarz.core.rules.BoardView
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * A small convolutional network that reads the whole board and answers who is winning.
 *
 * One set of [weights] serves every board size: the same windows slide over however many squares there
 * are. Two residual stages run at full size, four at a quarter of it so that far corners can reach each
 * other cheaply, and the answer is taken from averages, from what stands at the two heads, and from how
 * many squares each snake is predicted still to fill.
 *
 * `Float`, with only `+`, `*`, `/` and `sqrt` on the way to the last [portableExp]. IEEE-754 pins all of
 * those to the bit, so this satisfies SW-02 without small integers, which P1 of the 2026-12-22 agenda
 * also measured to be no cheaper. The trainer's answer is pinned by `BoardNetTest`.
 *
 * Planes carry a border one square wide, so a 3x3 window never needs an edge test. Everything is
 * allocated in the constructor. One instance belongs to one seat.
 */
internal class BoardNet(grid: Grid, private val weights: BoardNetWeights) {
    private val rows = grid.rows
    private val cols = grid.cols
    private val area = rows * cols
    private val width = weights.width
    private val coarseWidth = weights.coarseWidth
    private val stride = cols + 2
    private val plane = stride * (rows + 2)
    private val coarseRows = (rows + ZOOM - 1) / ZOOM
    private val coarseCols = (cols + ZOOM - 1) / ZOOM
    private val coarseStride = coarseCols + 2
    private val coarsePlane = coarseStride * (coarseRows + 2)

    private val planes = BoardPlanes(grid)
    private val bytes = ByteArray(planes.size)
    private val input = FloatArray(BoardNetWeights.INPUTS * plane)
    private val fine = FloatArray(width * plane)
    private val fineA = FloatArray(width * plane)
    private val fineB = FloatArray(width * plane)
    private val coarse = FloatArray(coarseWidth * coarsePlane)
    private val coarseA = FloatArray(coarseWidth * coarsePlane)
    private val coarseB = FloatArray(coarseWidth * coarsePlane)
    private val expected = FloatArray(plane)
    private val summary = FloatArray(3 * width + BoardNetWeights.COUNTS)

    /** Where the next layer's numbers start, walked forward by every layer in turn. */
    private var cursor = 0

    /** The chance, by this network's reckoning, that [slot] wins a position in which it is to act. */
    fun chanceOf(board: BoardView, slot: Int): Double {
        planes.measure(board)
        planes.into(slot, bytes, 0)
        return chanceOf(bytes)
    }

    /** As above, from a position [BoardPlanes] has already written down. */
    fun chanceOf(position: ByteArray): Double {
        val logit = logitOf(position).toDouble().coerceIn(-LOGIT_BOUND, LOGIT_BOUND)
        return 1.0 / (1.0 + portableExp(-logit))
    }

    fun logitOf(position: ByteArray): Float {
        val ownHead = position.indexOfKind(BoardPlanes.OWN_HEAD)
        val rivalHead = position.indexOfKind(BoardPlanes.RIVAL_HEAD)
        encode(position)

        cursor = 0
        convolve(input, BoardNetWeights.INPUTS, fine, width, rows, cols)
        rectify(fine)
        repeat(weights.fineBlocks) { block(fine, fineA, fineB, width, rows, cols) }
        shrink()
        rectify(coarse)
        repeat(weights.coarseBlocks) { block(coarse, coarseA, coarseB, coarseWidth, coarseRows, coarseCols) }
        grow()
        convolve(fine, width, fineA, width, rows, cols)
        rectify(fineA)

        summarise(position, ownHead, rivalHead)
        return answer()
    }

    override fun toString(): String = "BoardNet(${rows}x$cols, $weights)"

    // -- internals

    private fun ByteArray.indexOfKind(kind: Byte): Int {
        for (at in 0 until area) {
            if (this[at] == kind) {
                return at
            }
        }
        error("a position for the network needs both snakes on the board")
    }

    private fun padded(at: Int): Int = (at / cols + 1) * stride + at % cols + 1

    private fun encode(position: ByteArray) {
        input.fill(0f)
        // What lies past the edge is wall, exactly as a square inside the board can be.
        input.fill(1f, 0, plane)

        for (at in 0 until area) {
            val to = padded(at)
            val kind = position[at].toInt()
            input[to] = if (kind == BoardPlanes.WALL.toInt()) 1f else 0f
            if (kind > BoardPlanes.WALL) {
                input[(kind - 1) * plane + to] = 1f
            }
            input[CLEARS * plane + to] = (position[BoardPlanes.CLEARS * area + at].toInt() and 0xFF) / CLEARS_SCALE
            val owner = position[BoardPlanes.OWNER * area + at]
            if (owner != 0.toByte()) {
                input[(if (owner == BoardPlanes.MINE) MINE else THEIRS) * plane + to] = 1f
            }
            input[ARRIVAL * plane + to] = (position[BoardPlanes.ARRIVAL * area + at].toInt() and 0xFF) / ARRIVAL_SCALE
            input[INSIDE * plane + to] = 1f
        }
    }

    private fun block(x: FloatArray, a: FloatArray, b: FloatArray, width: Int, rows: Int, cols: Int) {
        convolve(x, width, a, width, rows, cols)
        rectify(a)
        convolve(a, width, b, width, rows, cols)
        for (i in x.indices) {
            val sum = x[i] + b[i]
            x[i] = if (sum > 0f) sum else 0f
        }
    }

    /** Adds each input plane's nine-weight window into each output plane, one pair of planes at a time. */
    private fun convolve(from: FloatArray, fromWidth: Int, into: FloatArray, intoWidth: Int, rows: Int, cols: Int) {
        val values = weights.values
        val s = cols + 2
        val size = s * (rows + 2)
        into.fill(0f)
        var w = cursor
        val biases = w + fromWidth * intoWidth * WINDOW
        for (o in 0 until intoWidth) {
            val bias = values[biases + o]
            for (row in 1..rows) {
                val start = o * size + row * s + 1
                into.fill(bias, start, start + cols)
            }
            for (i in 0 until fromWidth) {
                val w0 = values[w]
                val w1 = values[w + 1]
                val w2 = values[w + 2]
                val w3 = values[w + 3]
                val w4 = values[w + 4]
                val w5 = values[w + 5]
                val w6 = values[w + 6]
                val w7 = values[w + 7]
                val w8 = values[w + 8]
                w += WINDOW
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
        cursor = biases + intoWidth
    }

    /** One coarse square for every sixteen fine ones. A board that does not divide evenly runs out into zeros. */
    private fun shrink() {
        val values = weights.values
        val biases = cursor + width * coarseWidth * ZOOM * ZOOM
        for (o in 0 until coarseWidth) {
            val base = cursor + o * width * ZOOM * ZOOM
            for (row in 0 until coarseRows) {
                val down = minOf(ZOOM, rows - row * ZOOM)
                for (col in 0 until coarseCols) {
                    val across = minOf(ZOOM, cols - col * ZOOM)
                    var sum = values[biases + o]
                    for (i in 0 until width) {
                        for (r in 0 until down) {
                            val p = i * plane + (row * ZOOM + r + 1) * stride + col * ZOOM + 1
                            val w = base + (i * ZOOM + r) * ZOOM
                            for (c in 0 until across) {
                                sum += values[w + c] * fine[p + c]
                            }
                        }
                    }
                    coarse[o * coarsePlane + (row + 1) * coarseStride + col + 1] = sum
                }
            }
        }
        cursor = biases + coarseWidth
    }

    /** Mixes the coarse planes down to the fine width and adds each result to the squares it covers. */
    private fun grow() {
        val values = weights.values
        val biases = cursor + coarseWidth * width
        for (o in 0 until width) {
            for (row in 0 until coarseRows) {
                val down = minOf(ZOOM, rows - row * ZOOM)
                for (col in 0 until coarseCols) {
                    val across = minOf(ZOOM, cols - col * ZOOM)
                    val at = (row + 1) * coarseStride + col + 1
                    var sum = values[biases + o]
                    for (i in 0 until coarseWidth) {
                        sum += values[cursor + o * coarseWidth + i] * coarse[i * coarsePlane + at]
                    }
                    for (r in 0 until down) {
                        val p = o * plane + (row * ZOOM + r + 1) * stride + col * ZOOM + 1
                        for (c in 0 until across) {
                            fine[p + c] += sum
                        }
                    }
                }
            }
        }
        cursor = biases + width
    }

    private fun rectify(planes: FloatArray) {
        for (i in planes.indices) {
            if (planes[i] < 0f) {
                planes[i] = 0f
            }
        }
    }

    private fun summarise(position: ByteArray, ownHead: Int, rivalHead: Int) {
        val counts = 3 * width
        var margin = 0f
        for (slot in 0 until 2) {
            val total = predictedFill(position, slot)
            summary[counts + slot] = total / area
            margin += if (slot == 0) total else -total
        }
        cursor += 2 * width + 2
        summary[counts + 2] = margin / sqrt(area.toFloat())
        summary[counts + 3] = margin / (8f + abs(margin))
        summary[counts + 4] = margin / (64f + abs(margin))

        val own = padded(ownHead)
        val rival = padded(rivalHead)
        for (c in 0 until width) {
            var sum = 0f
            for (i in c * plane until (c + 1) * plane) {
                sum += fineA[i]
            }
            summary[c] = sum / area
            summary[width + c] = fineA[c * plane + own]
            summary[2 * width + c] = fineA[c * plane + rival]
        }
    }

    /** How many squares the snake in this seat is expected still to enter. */
    private fun predictedFill(position: ByteArray, slot: Int): Float {
        val values = weights.values
        expected.fill(values[cursor + 2 * width + slot])
        for (c in 0 until width) {
            val weight = values[cursor + slot * width + c]
            val shift = c * plane
            for (i in 0 until plane) {
                expected[i] = expected[i] + weight * fineA[shift + i]
            }
        }
        var total = 0f
        for (at in 0 until area) {
            if (position[at] != BoardPlanes.WALL) {
                val x = expected[padded(at)]
                total += 0.5f + 0.5f * x / (1f + abs(x))
            }
        }
        return total
    }

    private fun answer(): Float {
        val values = weights.values
        val biases = cursor + BoardNetWeights.HIDDEN * summary.size
        val last = biases + BoardNetWeights.HIDDEN
        var answer = values[last + BoardNetWeights.HIDDEN]
        for (unit in 0 until BoardNetWeights.HIDDEN) {
            var sum = values[biases + unit]
            for (i in summary.indices) {
                sum += values[cursor + unit * summary.size + i] * summary[i]
            }
            if (sum > 0f) {
                answer += values[last + unit] * sum
            }
        }
        return answer
    }

    private companion object {
        const val ZOOM = BoardNetWeights.ZOOM
        const val WINDOW = 9

        /** Input planes after the five that say what stands on a square. */
        const val CLEARS = 5
        const val MINE = 6
        const val THEIRS = 7
        const val ARRIVAL = 8
        const val INSIDE = 9

        const val CLEARS_SCALE = 64f
        const val ARRIVAL_SCALE = 32f

        /** Past this the answer is certain to every digit anybody reads. */
        const val LOGIT_BOUND = 30.0
    }
}
