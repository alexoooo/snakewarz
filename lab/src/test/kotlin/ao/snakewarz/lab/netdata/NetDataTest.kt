package ao.snakewarz.lab.netdata

import ao.snakewarz.botapi.registry.BotId
import ao.snakewarz.bots.ShippedBots
import ao.snakewarz.lab.arena.Openings
import ao.snakewarz.lab.arena.openingSetup
import ao.snakewarz.match.Match
import ao.snakewarz.match.MatchSetup
import ao.snakewarz.match.replay.MatchRecord
import ao.snakewarz.match.tournament.Contestant
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NetDataTest {
    @Test
    fun `a walked game keeps every stride-th position and says who won`() {
        val record = played()
        val walked = walkGame(record, game = 7, stride = 5, offset = 2)
        val expected = (0 until record.turnCount).count { it % 5 == 2 }

        assertEquals(expected, walked.kept)
        assertEquals(expected * PositionRecord(record.setup.grid()).size, walked.positions.size)

        val summary = ByteBuffer.wrap(walked.summary).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(7, summary.getInt())
        assertEquals(record.turnCount, summary.getShort().toInt())
        assertTrue(summary.getShort() in 0..record.turnCount)
        val winner = checkNotNull(record.outcome).winner
        assertEquals(
            if (winner.isNone) {
                1
            } else if (winner.index == 0) {
                2
            } else {
                0
            },
            summary.getInt(),
        )
    }

    @Test
    fun `every sampled decision marks exactly one of its moves`() {
        val record = played()
        val targets = (0 until record.turnCount step 3).toSet()
        val expert = Contestant(BotId("alphabeta"), budgetPerTurn = 50)
        val choices = moveChoicesOf(record, 0, targets, expert, checkNotNull(ShippedBots[expert.bot]))

        val entry = CHOICE_HEADER + PositionRecord(record.setup.grid()).size
        assertEquals(0, choices.bytes.size % entry)
        val chosen = (choices.bytes.indices step entry).count { choices.bytes[it + 1].toInt() == 1 }
        assertTrue(choices.decisions > 0)
        assertEquals(choices.decisions, chosen)
    }

    private fun played(): MatchRecord {
        val setup = openingSetup(
            MatchSetup.create(
                seed = 11,
                rows = 9,
                cols = 7,
                slots = listOf(BotId("chase"), BotId("space")),
            ),
            Openings.MIRRORED,
        )
        val match = Match(setup, ShippedBots)
        match.runToCompletion()
        return match.record()
    }
}
