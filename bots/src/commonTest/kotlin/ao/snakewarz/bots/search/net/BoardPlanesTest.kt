package ao.snakewarz.bots.search.net

import ao.snakewarz.bots.boardOf
import ao.snakewarz.core.grid.Direction
import ao.snakewarz.core.snake.SnakeId
import kotlin.test.Test
import kotlin.test.assertEquals

class BoardPlanesTest {
    @Test
    fun `each square says what stands on it from the reader's side`() {
        val board = boardOf(3, 5, 1 to 0, 1 to 4, walls = listOf(0 to 2))
        val planes = BoardPlanes(board.grid)
        planes.measure(board)

        assertEquals(listOf("..#..", "A...B", "....."), kindsOf(planes, slot = 0, rows = 3, cols = 5))
        assertEquals(listOf("..#..", "B...A", "....."), kindsOf(planes, slot = 1, rows = 3, cols = 5))
    }

    @Test
    fun `a body counts down to the move that vacates each square`() {
        val board = boardOf(4, 6, 0 to 0, 3 to 5)
        // Six moves apiece along opposite edges: half-speed growth leaves each snake four squares long.
        val moves = listOf(Direction.EAST, Direction.WEST)
        repeat(5) { for (direction in moves) board.apply(board.toAct, direction) }
        val snake = board.snake(SnakeId(0))
        val planes = BoardPlanes(board.grid)
        val bytes = ByteArray(planes.size)
        planes.measure(board)
        planes.into(0, bytes, 0)

        val area = board.grid.playableCount
        val first = if (snake.growsOnNextMove) 2 else 1
        for (i in 0 until snake.length) {
            val cell = snake.cellAt(i)
            val at = board.grid.rowOf(cell) * 6 + board.grid.colOf(cell)
            assertEquals(first + 2 * i, bytes[BoardPlanes.CLEARS * area + at].toInt(), "square $i from the tail")
        }
    }

    @Test
    fun `the two views agree about the board and swap the snakes`() {
        val board = boardOf(5, 5, 0 to 0, 4 to 4)
        val planes = BoardPlanes(board.grid)
        val mine = ByteArray(planes.size)
        val theirs = ByteArray(planes.size)
        planes.measure(board)
        planes.into(0, mine, 0)
        planes.into(1, theirs, 0)

        val area = board.grid.playableCount
        for (at in 0 until area) {
            val owner = mine[BoardPlanes.OWNER * area + at].toInt()
            assertEquals(if (owner == 0) 0 else 3 - owner, theirs[BoardPlanes.OWNER * area + at].toInt())
            assertEquals(mine[BoardPlanes.ARRIVAL * area + at], theirs[BoardPlanes.ARRIVAL * area + at])
        }
    }

    private fun kindsOf(planes: BoardPlanes, slot: Int, rows: Int, cols: Int): List<String> {
        val bytes = ByteArray(planes.size)
        planes.into(slot, bytes, 0)
        return List(rows) { row -> CharArray(cols) { ".#abAB"[bytes[row * cols + it].toInt()] }.concatToString() }
    }
}
