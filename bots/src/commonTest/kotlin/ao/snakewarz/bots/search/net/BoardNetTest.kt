package ao.snakewarz.bots.search.net

import ao.snakewarz.core.grid.Grid
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Pins [BoardNet] to the trainer's own forward pass.
 *
 * A mismatch would not fail anything else: it would only make a trained network play a little worse.
 * The expected answers were computed by PyTorch from the same weights and positions, both produced by
 * a formula so that neither has to be stored. The sizes cover a board that divides by four and two
 * that do not.
 */
class BoardNetTest {
    @Test
    fun `it answers what the trainer answers`() {
        val count = BoardNetWeights.countOf(4, 1, 6, 2)
        val weights = BoardNetWeights(4, 1, 6, 2, FloatArray(count) { weightAt(it) })

        assertEquals(0.35277015f, BoardNet(Grid(8, 8), weights).logitOf(positionOn(8, 8)), TOLERANCE)
        assertEquals(0.29522741f, BoardNet(Grid(10, 14), weights).logitOf(positionOn(10, 14)), TOLERANCE)
        assertEquals(0.23981917f, BoardNet(Grid(13, 7), weights).logitOf(positionOn(13, 7)), TOLERANCE)
    }

    private fun noise(at: Int): Long = at * 48_271L % 2_147_483_647L

    private fun weightAt(at: Int): Float = ((noise(at + 1) % 2_001 - 1_000) / 1_000.0 * 0.25).toFloat()

    private fun positionOn(rows: Int, cols: Int): ByteArray {
        val area = rows * cols
        val bytes = ByteArray(BoardPlanes.LAYERS * area)
        val kinds = byteArrayOf(0, 0, 0, 0, 0, 1, 2, 3)
        for (at in 0 until area) {
            val noise = noise(at)
            bytes[at] = kinds[(noise % 8).toInt()]
            bytes[BoardPlanes.CLEARS * area + at] = (noise % 256).toByte()
            bytes[BoardPlanes.OWNER * area + at] = (noise % 3).toByte()
            bytes[BoardPlanes.ARRIVAL * area + at] = (noise / 7 % 256).toByte()
        }
        bytes[area / 5] = BoardPlanes.OWN_HEAD
        bytes[area - area / 3] = BoardPlanes.RIVAL_HEAD
        return bytes
    }

    private companion object {
        const val TOLERANCE = 1e-5f
    }
}
