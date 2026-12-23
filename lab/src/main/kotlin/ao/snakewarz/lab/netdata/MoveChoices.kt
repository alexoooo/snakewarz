package ao.snakewarz.lab.netdata

import ao.snakewarz.botapi.Bot
import ao.snakewarz.botapi.Decision
import ao.snakewarz.botapi.Turn
import ao.snakewarz.botapi.registry.BotEntry
import ao.snakewarz.botapi.registry.BotFactory
import ao.snakewarz.botapi.registry.BotId
import ao.snakewarz.botapi.registry.BotRegistry
import ao.snakewarz.core.grid.Direction
import ao.snakewarz.match.Match
import ao.snakewarz.match.MatchSetup
import ao.snakewarz.match.StepResult
import ao.snakewarz.match.replay.MatchRecord
import ao.snakewarz.match.tournament.Contestant
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Every legal move at some positions of one game, and which of them the expert chose. */
internal class MoveChoices(val bytes: ByteArray, val decisions: Int)

/**
 * Asks [expert] what it would play at the turns in [targets], and records the board after each move.
 *
 * The game itself follows [record] exactly, so the expert never chooses its own positions. One entry
 * is a four-byte header, the direction, whether the expert chose it, whether it ends the game and a
 * spare, followed by a [PositionRecord] of the board as the opponent then finds it.
 */
internal fun moveChoicesOf(
    record: MatchRecord,
    game: Int,
    targets: Set<Int>,
    expert: Contestant,
    expertEntry: BotEntry,
): MoveChoices {
    val original = record.setup
    val allowance = requireNotNull(expert.budgetPerTurn) { "an expert needs an explicit budget" }
    val setup = MatchSetup(
        seed = original.seed,
        rows = original.rows,
        cols = original.cols,
        rules = original.rules,
        budgetPerTurn = allowance,
        slots = original.slots,
        turnOrder = original.turnOrder(),
        spawns = original.spawns(),
        walls = original.walls(),
        budgets = IntArray(original.slotCount) { allowance },
        slotParams = List(original.slotCount) { expert.params },
    )

    val writer = PositionRecord(setup.grid())
    val room = targets.size * Direction.entries.size * (CHOICE_HEADER + writer.size)
    val into = ByteBuffer.allocate(room).order(ByteOrder.LITTLE_ENDIAN)
    var decisions = 0
    var failure: Throwable? = null

    val registry = object : BotRegistry {
        override val entries: List<BotEntry> get() = emptyList()

        override fun get(id: BotId): BotEntry = BotEntry(
            id,
            "Move choices",
            BotFactory { botSetup ->
                val thinker = expertEntry.factory.create(botSetup)
                object : Bot {
                    override val interactive: Boolean get() = true

                    override fun chooseMove(turn: Turn): Decision {
                        val at = turn.board.turnIndex
                        if (at in targets && turn.legalMoves.size > 1) {
                            try {
                                writeChoices(turn, game, thinker, writer, into)
                                decisions++
                            } catch (thrown: Throwable) {
                                failure = failure ?: thrown
                            }
                        }
                        return if (at < record.moves.size) Decision.Move(record.moves[at]) else Decision.Pending
                    }
                }
            },
        )
    }

    val match = Match(setup, registry)
    while (match.outcome == null && match.step() != StepResult.AwaitingInput) {
        failure?.let { throw it }
    }
    failure?.let { throw it }
    return MoveChoices(into.array().copyOf(into.position()), decisions)
}

private fun writeChoices(turn: Turn, game: Int, expert: Bot, writer: PositionRecord, into: ByteBuffer) {
    val chosen = (expert.chooseMove(turn) as Decision.Move).direction
    for (direction in Direction.entries) {
        if (direction !in turn.legalMoves) {
            continue
        }
        // Free, and it puts the arena back on the live board whatever the expert left it as.
        val arena = turn.scratch.playout(cost = 0)
        arena.advance(direction)
        into.put(direction.ordinal.toByte())
        into.put(if (direction == chosen) 1 else 0)
        into.put(if (arena.outcome != null) 1 else 0)
        into.put(0)
        writer.write(arena.board, game, met = false, into)
    }
}

internal const val CHOICE_HEADER: Int = 4
