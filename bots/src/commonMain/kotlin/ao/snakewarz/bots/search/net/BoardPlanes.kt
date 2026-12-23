package ao.snakewarz.bots.search.net

import ao.snakewarz.bots.search.puct.TempoOwnership
import ao.snakewarz.core.grid.Grid
import ao.snakewarz.core.rules.BoardView
import ao.snakewarz.core.snake.SnakeId
import ao.snakewarz.core.snake.SnakeView

/**
 * A two-snake position as four bytes a square — what a network that sees the whole board is handed.
 *
 * Public because `:lab` writes training data through it, for the reason `PositionFeatures` is: one
 * definition read by the trainer and by [BoardNet], so the two cannot drift apart. No released bot
 * plays from it: [BoardNetBot] is seated only by `:lab`, for the 2026-12-22 research agenda.
 *
 * ### Why this works at any size when `PositionFeatures` says a board plane cannot
 *
 * That argument holds for a network with a fixed-size input layer. A fully convolutional one slides
 * the same weights over however many squares there are, so the encoding only has to say what is on
 * each square. It says nothing about whether such a network *plays* well at a size it never saw.
 *
 * ### The layers
 *
 * Row-major over the playable squares, one layer after another, always from the view of the slot
 * passed to [into]:
 *
 * - **[KIND]**: what stands there, one of the constants below.
 * - **[CLEARS]**: how many of its owner's moves until a body square is vacated if the snake keeps
 *   moving, or zero where there is no body. A tail retracts on alternating moves.
 * - **[OWNER]**: who gets there first by [TempoOwnership]'s reckoning. Handed over rather than left to
 *   be learned, because a flood fill is what a small stack of convolutions is worst at.
 * - **[ARRIVAL]**: how many moves that takes.
 *
 * The last three saturate at 255. Allocation-free after the constructor: [measure] once per position,
 * then [into] per slot.
 */
public class BoardPlanes(private val grid: Grid) {
    private val space = TempoOwnership(grid, SLOTS)
    private var measured: BoardView? = null

    /** Bytes one position takes. */
    public val size: Int = LAYERS * grid.playableCount

    /** Runs the one sweep both slots' views share. */
    public fun measure(board: BoardView) {
        require(board.snakeCount == SLOTS) { "this encoding seats two snakes, was handed ${board.snakeCount}" }
        require(board.rules.growEveryNthMove == MOVES_PER_RETRACTION) { "tails here are read at half-speed growth" }
        space.measure(board)
        measured = board
    }

    /** Writes [slot]'s view of the position measured last into [size] bytes of [bytes] from [offset]. */
    public fun into(slot: Int, bytes: ByteArray, offset: Int) {
        val board = checkNotNull(measured) { "measure a position before reading it" }
        require(offset >= 0 && bytes.size - offset >= size) { "a position needs $size bytes" }

        val area = grid.playableCount
        var at = offset
        for (row in 0 until grid.rows) {
            for (col in 0 until grid.cols) {
                val cell = grid.cellAt(row, col)
                val first = space.ownerOf(cell)
                val free = board.isFree(cell)
                bytes[at + KIND * area] = if (board.isWall(cell)) WALL else FREE
                bytes[at + CLEARS * area] = 0
                bytes[at + OWNER * area] =
                    if (first == TempoOwnership.NOBODY) {
                        0
                    } else if (first == slot) {
                        MINE
                    } else {
                        THEIRS
                    }
                bytes[at + ARRIVAL * area] =
                    if (free && first != TempoOwnership.NOBODY) saturated(space.distanceTo(cell)) else 0
                at++
            }
        }

        body(board.snake(SnakeId(slot)), OWN_BODY, OWN_HEAD, bytes, offset)
        body(board.snake(SnakeId(1 - slot)), RIVAL_BODY, RIVAL_HEAD, bytes, offset)
    }

    override fun toString(): String = "BoardPlanes(${grid.rows}x${grid.cols})"

    // -- internals

    private fun body(snake: SnakeView, square: Byte, head: Byte, bytes: ByteArray, offset: Int) {
        val area = grid.playableCount
        val firstRetraction = if (snake.growsOnNextMove) 2 else 1
        for (i in 0 until snake.length) {
            val cell = snake.cellAt(i)
            val at = offset + grid.rowOf(cell) * grid.cols + grid.colOf(cell)
            bytes[at + KIND * area] = square
            bytes[at + CLEARS * area] = saturated(firstRetraction + MOVES_PER_RETRACTION * i)
        }
        val cell = snake.head
        bytes[offset + grid.rowOf(cell) * grid.cols + grid.colOf(cell) + KIND * area] = head
    }

    private fun saturated(value: Int): Byte = (if (value > CEILING) CEILING else value).toByte()

    public companion object {
        public const val KIND: Int = 0
        public const val CLEARS: Int = 1
        public const val OWNER: Int = 2
        public const val ARRIVAL: Int = 3
        public const val LAYERS: Int = 4

        public const val FREE: Byte = 0
        public const val WALL: Byte = 1
        public const val OWN_BODY: Byte = 2
        public const val RIVAL_BODY: Byte = 3
        public const val OWN_HEAD: Byte = 4
        public const val RIVAL_HEAD: Byte = 5

        public const val MINE: Byte = 1
        public const val THEIRS: Byte = 2

        private const val SLOTS = 2
        private const val CEILING = 255

        /** Snakes grow every second move, so a tail gives a square back every second move too. */
        private const val MOVES_PER_RETRACTION = 2
    }
}
