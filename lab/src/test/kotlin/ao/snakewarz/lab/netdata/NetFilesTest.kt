package ao.snakewarz.lab.netdata

import ao.snakewarz.bots.search.net.BoardNetWeights
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class NetFilesTest {
    @Test
    fun `a file is its shape and then its weights`() {
        val weights = NetFiles.decode(fileOf(BoardNetWeights.countOf(4, 1, 6, 2)))

        assertEquals(4, weights.width)
        assertEquals(1, weights.fineBlocks)
        assertEquals(6, weights.coarseWidth)
        assertEquals(2, weights.coarseBlocks)
    }

    @Test
    fun `a file cut short is refused rather than read as a smaller network`() {
        assertFailsWith<IllegalArgumentException> { NetFiles.decode(fileOf(BoardNetWeights.countOf(4, 1, 6, 2) - 1)) }
    }

    private fun fileOf(weights: Int): ByteArray {
        val buffer = ByteBuffer.allocate((4 + weights) * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        for (part in intArrayOf(4, 1, 6, 2)) {
            buffer.putInt(part)
        }
        return buffer.array()
    }
}
