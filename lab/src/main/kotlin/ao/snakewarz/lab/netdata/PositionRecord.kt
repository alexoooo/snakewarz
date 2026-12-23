package ao.snakewarz.lab.netdata

import ao.snakewarz.bots.search.learned.PositionFeatures
import ao.snakewarz.bots.search.net.BoardPlanes
import ao.snakewarz.core.grid.Grid
import ao.snakewarz.core.rules.BoardView
import ao.snakewarz.core.snake.SnakeId
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * One position as a fixed-size little-endian record, so a trainer can map a file rather than parse it.
 *
 * Both models under test read the *same* record: the twenty-nine readings of each slot, and the
 * whole board from slot 0's side. A comparison between them is then about the models and never about
 * which positions each one happened to be shown. The other slot's view is slot 0's with the two
 * snakes exchanged, so it is not stored.
 *
 * | bytes | what |
 * |---|---|
 * | 4 | game, an index into the games file |
 * | 2 | turn index |
 * | 1 | slot to act |
 * | 1 | bit 0: slot 0 grows next, bit 1: slot 1 does, bit 2: the snakes have met |
 * | 2 x 29 x 4 | `PositionFeatures`, slot 0 then slot 1, as floats |
 * | 4 x squares | `BoardPlanes`, from slot 0 |
 */
internal class PositionRecord(grid: Grid) {
    private val features = PositionFeatures(grid, SLOTS)
    private val planes = BoardPlanes(grid)
    private val row = DoubleArray(PositionFeatures.LENGTH)
    private val squares = ByteArray(planes.size)

    val size: Int = HEADER + SLOTS * PositionFeatures.LENGTH * Float.SIZE_BYTES + planes.size

    fun write(board: BoardView, game: Int, met: Boolean, into: ByteBuffer) {
        check(into.order() == ByteOrder.LITTLE_ENDIAN) { "records are little-endian" }
        val grows = (if (board.snake(SnakeId(0)).growsOnNextMove) 1 else 0) +
            (if (board.snake(SnakeId(1)).growsOnNextMove) 2 else 0)
        into.putInt(game)
        into.putShort(board.turnIndex.toShort())
        into.put(board.toAct.index.toByte())
        into.put((grows + (if (met) 4 else 0)).toByte())

        features.measure(board)
        for (slot in 0 until SLOTS) {
            features.into(slot, row)
            for (value in row) {
                into.putFloat(value.toFloat())
            }
        }

        planes.measure(board)
        planes.into(0, squares, 0)
        into.put(squares)
    }

    companion object {
        const val SLOTS = 2
        private const val HEADER = 8
    }
}
