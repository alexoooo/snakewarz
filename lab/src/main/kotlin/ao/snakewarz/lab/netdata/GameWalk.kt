package ao.snakewarz.lab.netdata

import ao.snakewarz.core.grid.Grid
import ao.snakewarz.core.rules.BoardView
import ao.snakewarz.core.snake.SnakeId
import ao.snakewarz.match.Match
import ao.snakewarz.match.StepResult
import ao.snakewarz.match.replay.MatchRecord
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** One replayed game: how it ended, where everybody went, and the positions kept from it. */
internal class WalkedGame(val summary: ByteArray, val positions: ByteArray, val kept: Int)

/**
 * Replays [record], keeping every [stride]-th position from [offset].
 *
 * The summary is little-endian and fixed-size for a geometry: game index, turn count, the turn the
 * snakes first met, slot 0's result, a hash of the move stream, then for each slot the last turn it
 * entered each square or -1. That last part is what lets a trainer ask who ends up using a square,
 * which is a far richer lesson than one win a game.
 */
internal fun walkGame(record: MatchRecord, game: Int, stride: Int, offset: Int): WalkedGame {
    val match = Match.playback(record)
    val grid = match.grid
    val writer = PositionRecord(grid)
    val turns = record.turnCount
    val positions = ByteBuffer.allocate((turns / stride + 1) * writer.size).order(ByteOrder.LITTLE_ENDIAN)
    val entered = Array(PositionRecord.SLOTS) { ShortArray(grid.playableCount) { -1 } }
    var metAt = NEVER
    var hash = HASH_SEED
    var kept = 0

    while (match.outcome == null) {
        val board = match.view
        if (metAt == NEVER && haveMet(grid, board)) {
            metAt = board.turnIndex
        }
        if (board.turnIndex % stride == offset) {
            writer.write(board, game, metAt != NEVER, positions)
            kept++
        }

        val mover = board.toAct
        if (match.step() == StepResult.AwaitingInput) {
            break
        }
        val head = board.snake(mover).head
        val square = grid.rowOf(head) * grid.cols + grid.colOf(head)
        entered[mover.index][square] = board.turnIndex.toShort()
        hash = (hash xor square.toLong()) * HASH_PRIME
    }

    val outcome = checkNotNull(match.outcome) { "game $game stopped before it ended" }
    val summary = ByteBuffer.allocate(summarySizeOf(grid)).order(ByteOrder.LITTLE_ENDIAN)
    summary.putInt(game)
    summary.putShort(match.turnIndex.toShort())
    summary.putShort((if (metAt == NEVER) match.turnIndex else metAt).toShort())
    summary.putInt(
        if (outcome.winner.isNone) {
            DRAW
        } else if (outcome.winner.index == 0) {
            WIN
        } else {
            LOSS
        },
    )
    summary.putInt(0)
    summary.putLong(hash)
    for (slot in entered) {
        for (turn in slot) {
            summary.putShort(turn)
        }
    }
    return WalkedGame(summary.array(), positions.array().copyOf(kept * writer.size), kept)
}

internal fun summarySizeOf(grid: Grid): Int =
    SUMMARY_HEADER + PositionRecord.SLOTS * grid.playableCount * Short.SIZE_BYTES

/**
 * Whether either head stands beside the other snake, corners included.
 *
 * Read every turn, so the first turn it holds is the moment the snakes first came into contact. A
 * body cannot touch the other without a head having been there first.
 */
private fun haveMet(grid: Grid, board: BoardView): Boolean {
    for (slot in 0 until PositionRecord.SLOTS) {
        val head = board.snake(SnakeId(slot)).head
        val rival = board.snake(SnakeId(1 - slot))
        for (i in 0 until rival.length) {
            val cell = rival.cellAt(i)
            if (abs(grid.rowOf(cell) - grid.rowOf(head)) <= 1 && abs(grid.colOf(cell) - grid.colOf(head)) <= 1) {
                return true
            }
        }
    }
    return false
}

private const val NEVER = -1
private const val SUMMARY_HEADER = 24
private const val LOSS = 0
private const val DRAW = 1
private const val WIN = 2
private const val HASH_SEED = -3750763034362895579L
private const val HASH_PRIME = 1099511628211L
