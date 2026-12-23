package ao.snakewarz.bots.search.net

import ao.snakewarz.botapi.Bot
import ao.snakewarz.botapi.BotSetup
import ao.snakewarz.botapi.Decision
import ao.snakewarz.botapi.Turn
import ao.snakewarz.botapi.knob.BotParams
import ao.snakewarz.botapi.registry.BotEntry
import ao.snakewarz.botapi.registry.BotFactory
import ao.snakewarz.botapi.registry.BotId
import ao.snakewarz.bots.AppraisalTape
import ao.snakewarz.bots.ShippedBots
import ao.snakewarz.bots.search.puct.TempoOwnership
import ao.snakewarz.core.grid.Direction
import ao.snakewarz.core.snake.SnakeId
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * What one call of a convolutional network costs, before anybody trains one.
 *
 * P1 of the 2026-12-22 research agenda. The weights are random, because a price depends on the shape
 * and not on what it learned, and the positions are [AppraisalTape]'s fixed line, encoded the way a
 * real network would be handed them — the arrival sweep included, since that is part of the bill.
 *
 * Entrants take turns **within** a pass rather than each running all of its passes together, so a
 * clock step in the machine lands on every row alike and shows up in `uct`, the control.
 */
class NetCostBenchmark {
    @Test
    fun `a network call on a small board`() = price(rows = 12, repeats = 16)

    @Test
    fun `a network call on a medium board`() = price(rows = 20, repeats = 4)

    @Test
    fun `a network call on a large board`() = price(rows = 40, repeats = 1)

    private fun price(rows: Int, repeats: Int) {
        val tape = AppraisalTape(rows, rows)
        val control = ShippedBots.entryOf(BotId("uct"))
        val searcher = ShippedBots.entryOf(BotId("alphabeta"))
        val rowsOf = listOf(
            "uct control" to control,
            "zoomed float" to subject { FloatCaller(it, ConvShape.ZOOMED, repeats) },
            "half float" to subject { FloatCaller(it, ConvShape.HALF, repeats) },
            "zoomed counting" to subject { FloatCaller(it, ConvShape.ZOOMED, repeats, counting = true) },
            "half counting" to subject { FloatCaller(it, ConvShape.HALF, repeats, counting = true) },
            "plain float" to subject { FloatCaller(it, ConvShape.PLAIN, repeats) },
            "zoomed int" to subject { IntCaller(it, ConvShape.ZOOMED, repeats) },
            "encode only" to subject { EncodeOnly(it, repeats) },
            "board net" to subject { BoardNetCaller(it, repeats) },
            "alphabeta" to searcher,
        )

        for ((_, entry) in rowsOf) {
            tape.time(entry, BotParams.EMPTY, CONTROL_BUDGET, passes = 1)
        }

        val timings = List(rowsOf.size) { mutableListOf<AppraisalTape.Timing>() }
        repeat(PASSES) {
            for ((at, row) in rowsOf.withIndex()) {
                timings[at] += tape.time(row.second, BotParams.EMPTY, CONTROL_BUDGET, passes = 1)
            }
        }

        for ((at, row) in rowsOf.withIndex()) {
            val calls = if (row.second === control || row.second === searcher) 1 else repeats
            val means = timings[at].map { it.mean / calls }
            val worst = timings[at].map { it.worst / calls }
            println(
                "[bench] net ${rows}x$rows ${row.first}: ${means.sorted()[PASSES / 2]} us median, " +
                    "${worst.max()} us worst, over ${tape.appraisals} of ${tape.lineTurns} turns, " +
                    "passes ${means.joinToString("/")}",
            )
            assertTrue(means.max() < CEILING_MICROS, "${row.first} took ${means.max()} us a call")
        }
    }

    private fun subject(build: (BotSetup) -> Bot): BotEntry = BotEntry(BotId("net"), "Net", BotFactory(build))

    /** The planes a network reads, written into whichever array type the subject under test uses. */
    private class Encoder(setup: BotSetup, private val put: (plane: Int, at: Int, value: Int) -> Unit) {
        private val grid = setup.grid
        private val self = setup.self
        private val rival = SnakeId(1 - self.index)
        private val space = TempoOwnership(grid, 2)

        fun encode(turn: Turn) {
            val board = turn.board
            space.measure(board)
            for (row in 0 until grid.rows) {
                for (col in 0 until grid.cols) {
                    val cell = grid.cellAt(row, col)
                    val at = cell.index
                    val owner = board.ownerOf(cell)
                    val first = space.ownerOf(cell)
                    put(0, at, if (board.isWall(cell)) 1 else 0)
                    put(1, at, if (owner == self) 1 else 0)
                    put(2, at, if (owner == rival) 1 else 0)
                    put(3, at, if (first == self.index) 1 else 0)
                    put(4, at, if (first == rival.index) 1 else 0)
                    put(5, at, if (board.snake(self).growsOnNextMove) 1 else 0)
                    put(6, at, if (board.snake(rival).growsOnNextMove) 1 else 0)
                }
            }
            put(7, board.snake(self).head.index, 1)
            put(8, board.snake(rival).head.index, 1)
            put(9, board.snake(self).tail.index, 1)
        }
    }

    private class FloatCaller(
        setup: BotSetup,
        shape: ConvShape,
        private val repeats: Int,
        counting: Boolean = false,
    ) : Bot {
        private val net = FloatNet(shape, setup.grid.rows, setup.grid.cols, counting)
        private val plane = setup.grid.cellCount
        private val encoder = Encoder(setup) { p, at, value -> net.input[p * plane + at] = value.toFloat() }
        private var sink = 0f

        override fun chooseMove(turn: Turn): Decision {
            repeat(repeats) {
                net.input.fill(0f)
                encoder.encode(turn)
                sink += net.forward()
            }
            return answer(sink > 0f)
        }
    }

    /** The network that plays, at the size P2 passed. Its weights are noise, which costs the same. */
    private class BoardNetCaller(setup: BotSetup, private val repeats: Int) : Bot {
        private val net = BoardNet(setup.grid, WEIGHTS)
        private val self = setup.self.index
        private var sink = 0.0

        override fun chooseMove(turn: Turn): Decision {
            repeat(repeats) { sink += net.chanceOf(turn.board, self) }
            return answer(sink > 0.0)
        }

        private companion object {
            val WEIGHTS = BoardNetWeights(
                width = 16,
                fineBlocks = 2,
                coarseWidth = 32,
                coarseBlocks = 4,
                values = FloatArray(BoardNetWeights.countOf(16, 2, 32, 4)) { (it * 7_919L % 2_001 - 1_000) / 20_000f },
            )
        }
    }

    private class IntCaller(setup: BotSetup, shape: ConvShape, private val repeats: Int) : Bot {
        private val net = IntNet(shape, setup.grid.rows, setup.grid.cols)
        private val plane = setup.grid.cellCount
        private val encoder =
            Encoder(setup) { p, at, value -> net.input[p * plane + at] = (value * IntNet.ONE).toShort() }
        private var sink = 0

        override fun chooseMove(turn: Turn): Decision {
            repeat(repeats) {
                net.input.fill(0)
                encoder.encode(turn)
                sink += net.forward()
            }
            return answer(sink > 0)
        }
    }

    private class EncodeOnly(setup: BotSetup, private val repeats: Int) : Bot {
        private val planes = FloatArray(ConvShape.INPUTS * setup.grid.cellCount)
        private val plane = setup.grid.cellCount
        private val encoder = Encoder(setup) { p, at, value -> planes[p * plane + at] = value.toFloat() }

        override fun chooseMove(turn: Turn): Decision {
            repeat(repeats) {
                planes.fill(0f)
                encoder.encode(turn)
            }
            return answer(planes[planes.size / 2] > 0f)
        }
    }

    private companion object {
        /** Seven rather than five, so one bad pass cannot reach the median. */
        const val PASSES = 7

        /** What `uct` and `alphabeta` are given. The network subjects spend none of it. */
        const val CONTROL_BUDGET = 1_000

        /** A crash guard, far above anything worth playing with. The printed figures are the result. */
        const val CEILING_MICROS = 5_000_000L

        /** Reads the sink, so the work above it cannot be optimised away. */
        fun answer(positive: Boolean): Decision =
            Decision.Move(if (positive) Direction.NORTH else Direction.SOUTH)
    }
}
