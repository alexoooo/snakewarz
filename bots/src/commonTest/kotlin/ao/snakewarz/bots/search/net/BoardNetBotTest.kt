package ao.snakewarz.bots.search.net

import ao.snakewarz.botapi.Decision
import ao.snakewarz.botapi.registry.BotEntry
import ao.snakewarz.botapi.registry.BotId
import ao.snakewarz.bots.HeadlessMatch
import ao.snakewarz.bots.ShippedBots
import ao.snakewarz.bots.boardOf
import ao.snakewarz.bots.moveOn
import ao.snakewarz.bots.search.AlphaBetaBot
import ao.snakewarz.bots.setupFor
import ao.snakewarz.bots.turnOn
import ao.snakewarz.core.Budget
import ao.snakewarz.core.grid.Direction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** [BoardNetBot] with a network of noise, so nothing here depends on what training found. */
class BoardNetBotTest {
    @Test
    fun `it plays legally to the end and plays the same game twice`() {
        val first = playedAgainst(ShippedBots.entryOf(BotId("space")))
        val second = playedAgainst(ShippedBots.entryOf(BotId("space")))

        assertEquals(first.moves(), second.moves())
        for (recorded in first.decisions) {
            val decision = recorded.decision
            assertTrue(
                decision is Decision.Move && (recorded.legal.isEmpty || decision.direction in recorded.legal),
                "answered $decision with ${recorded.legal} available",
            )
        }
    }

    @Test
    fun `it never takes a move the search proves lost`() {
        // Three steps west leave the first snake two squares long, with a dead end one step further on.
        val board = boardOf(5, 9, 2 to 4, 4 to 8, walls = listOf(1 to 0, 3 to 0))
        repeat(3) {
            board.apply(board.toAct, Direction.WEST)
            board.apply(board.toAct, Direction.NORTH)
        }
        val self = board.toAct
        val margins = DoubleArray(Direction.entries.size)
        AlphaBetaBot(setupFor(board, self)).appraiseMoves(turnOn(board, self, Budget(SEARCH)), margins)

        assertTrue(AlphaBetaBot.isLost(margins[Direction.WEST.ordinal]), "the search should prove the dead end lost")
        for (salt in 0 until 8) {
            assertNotEquals(Direction.WEST, moveOn(board, budget = Budget(SEARCH)) { BoardNetBot(it, noise(salt)) })
        }
    }

    @Test
    fun `any match but a duel is left to alpha-beta`() {
        val board = boardOf(9, 9, 0 to 0, 8 to 8, 0 to 8)

        assertEquals(
            moveOn(board, budget = Budget(SEARCH)) { AlphaBetaBot(it) },
            moveOn(board, budget = Budget(SEARCH)) { BoardNetBot(it, noise(0)) },
        )
    }

    private fun playedAgainst(rival: BotEntry): HeadlessMatch {
        val subject = BotEntry(BotId("net"), "Net", BoardNetResearch.factory(noise(0)))
        val match = HeadlessMatch(listOf(subject, rival), rows = 9, cols = 10, seed = 11, budgetPerTurn = SEARCH)
        match.run()
        return match
    }

    private fun noise(salt: Int): BoardNetWeights {
        val count = BoardNetWeights.countOf(4, 1, 6, 2)
        return BoardNetWeights(4, 1, 6, 2, FloatArray(count) { ((it + salt + 1) * 7_919L % 2_001 - 1_000) / 4_000f })
    }

    private companion object {
        const val SEARCH = 200
    }
}
