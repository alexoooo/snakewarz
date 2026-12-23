package ao.snakewarz.bots.search

import ao.snakewarz.core.grid.Grid

/**
 * The point `MovePrior`'s own sweep settled on, which its KDoc records, `puct` does not ship and
 * `uct` cannot name.
 *
 * Here rather than in either of its readers because [RolloutPolicyTest] samples it and
 * [RolloutPolicyBenchmark] prices it, and those two figures are only worth reading together while
 * they are about the same weights.
 */
internal object SweptPrior {
    /** `PuctBot.PRIOR_LIBERTY`'s default — the whole of the prior that bot ships. */
    const val SHIPPED_LIBERTY = 0.5

    /** `PuctBot.PRIOR_WALL`'s default, and the one coordinate the sweep left where it started. */
    const val SHIPPED_WALL = 0.0

    const val PINCH = 0.8
    const val TAIL = 0.8
    const val TEMPERATURE = 0.9

    fun on(grid: Grid): RolloutPolicy =
        RolloutPolicy(RolloutPolicy.PRIOR, grid, SHIPPED_LIBERTY, PINCH, SHIPPED_WALL, TAIL, TEMPERATURE)
}
