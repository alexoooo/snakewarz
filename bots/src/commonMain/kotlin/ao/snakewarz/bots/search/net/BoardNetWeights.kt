package ao.snakewarz.bots.search.net

/**
 * A trained [BoardNet]: how wide each part is, and every number in it.
 *
 * Immutable and shared between seats. [values] holds, in order and each as weights then biases: the
 * stem, the fine blocks, the shrinking layer, the coarse blocks, the growing layer, the fusing layer,
 * the two fill predictions, the hidden layer, and the answer. A weight is addressed by output plane,
 * then input plane, then row and column, which is the trainer's own order.
 */
public class BoardNetWeights(
    public val width: Int,
    public val fineBlocks: Int,
    public val coarseWidth: Int,
    public val coarseBlocks: Int,
    values: FloatArray,
) {
    internal val values: FloatArray = values.copyOf()

    init {
        require(width > 0 && fineBlocks >= 0 && coarseWidth > 0 && coarseBlocks >= 0) {
            "a network needs planes to work in, was handed $width/$fineBlocks/$coarseWidth/$coarseBlocks"
        }
        val needed = countOf(width, fineBlocks, coarseWidth, coarseBlocks)
        require(values.size == needed) { "this shape takes $needed weights, was handed ${values.size}" }
    }

    override fun toString(): String = "BoardNetWeights($width/$fineBlocks/$coarseWidth/$coarseBlocks)"

    public companion object {
        /** Planes a position is encoded as. */
        internal const val INPUTS: Int = 10

        /** How far one side shrinks in the zoomed-out middle. */
        internal const val ZOOM: Int = 4

        /** Units in the layer that turns the summary into an answer. */
        internal const val HIDDEN: Int = 32

        /** Readings of the two predicted fills that join the plane summaries. */
        internal const val COUNTS: Int = 5

        /** Numbers a network of this shape holds. */
        public fun countOf(width: Int, fineBlocks: Int, coarseWidth: Int, coarseBlocks: Int): Int {
            val summary = 3 * width + COUNTS
            return layer(INPUTS, width, 9) +
                2 * fineBlocks * layer(width, width, 9) +
                layer(width, coarseWidth, ZOOM * ZOOM) +
                2 * coarseBlocks * layer(coarseWidth, coarseWidth, 9) +
                layer(coarseWidth, width, 1) +
                layer(width, width, 9) +
                layer(width, 2, 1) +
                layer(summary, HIDDEN, 1) +
                layer(HIDDEN, 1, 1)
        }

        private fun layer(from: Int, into: Int, window: Int): Int = from * into * window + into
    }
}
