package ao.snakewarz.bots.search.uct

import ao.snakewarz.botapi.knob.BotParams
import ao.snakewarz.botapi.registry.BotEntry
import ao.snakewarz.botapi.registry.BotId
import ao.snakewarz.bots.AppraisalTape
import ao.snakewarz.bots.HeadlessMatch
import ao.snakewarz.bots.SHIPPED_BUDGET
import ao.snakewarz.bots.ShippedBots
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.TimeSource

/**
 * What truncating a rollout costs per turn: the clock half of the experiment [RolloutTruncationTest]
 * records the strength of.
 *
 * A truncated search that costs *more* per turn has not made the trade it appears to have made, and
 * an allowance cannot show that, because a truncated iteration and a full one are each charged one.
 *
 * Prefixed `[bench]` like [ao.snakewarz.bots.ThroughputBenchmark], and read the same way:
 *
 * ```
 * ./gradlew :bots:jvmBenchmark --tests '*RolloutTruncationBenchmark*'
 * ```
 */
class RolloutTruncationBenchmark {
    @Test
    fun `truncating the rollout is timed at three depths`() {
        val truncated = DEPTHS.map { BotParams(mapOf(UctBot.ROLLOUT_DEPTH.name to it.toString())) }

        // Time everything once before timing anything for real. Introducing a second implementation
        // of the rollout part-way through a run turns shared call sites polymorphic and the JIT
        // rebuilds them, which showed up as the *unchanged* bot appearing to slow down fourfold
        // between two identical measurements.
        microsPerTurn(BotParams.EMPTY)
        truncated.forEach { microsPerTurn(it) }

        val fullMicros = microsPerTurn(BotParams.EMPTY)
        for (i in DEPTHS.indices) {
            println(
                "[bench] rolloutDepth ${DEPTHS[i]}: " +
                    "${microsPerTurn(truncated[i])} us/turn against full's $fullMicros",
            )
        }
    }

    @Test
    fun `what truncating costs at the shipped allowance is the half the lead has never had`() {
        val depth = BotParams(mapOf(UctBot.ROLLOUT_DEPTH.name to HEADLINE_DEPTH.toString()))

        for (side in SHIPPED_SIDES) {
            val tape = AppraisalTape(side, side)

            // Both settings several times before either is timed: the first passes are interpreted,
            // and the tiering finishing inside the block reads exactly like the machine drifting.
            repeat(WARMUPS) {
                tape.time(uct, BotParams.EMPTY, SHIPPED_BUDGET, passes = 1)
                tape.time(uct, depth, SHIPPED_BUDGET, passes = 1)
            }

            val allowance = EQUAL_CLOCK[side] ?: error("no equal-clock allowance for ${side}x$side")

            val opening = median(tape, BotParams.EMPTY, SHIPPED_BUDGET)
            val truncated = median(tape, depth, SHIPPED_BUDGET)
            val matched = median(tape, depth, allowance)
            val closing = median(tape, BotParams.EMPTY, SHIPPED_BUDGET)
            val control = (opening + closing) / 2

            println(
                "[bench] rolloutDepth $HEADLINE_DEPTH ${side}x$side: $truncated us/turn at " +
                    "$SHIPPED_BUDGET (${truncated * 100 / control}% of the undepthed bot's $control), " +
                    "$matched us/turn at $allowance (${matched * 100 / control}%), " +
                    "over ${tape.appraisals} of ${tape.lineTurns} turns",
            )
            println(
                "[bench] rolloutDepth control ${side}x$side budget $SHIPPED_BUDGET: " +
                    "$opening then $closing us/turn",
            )

            assertTrue(
                closing * LOADED_MACHINE > opening && opening * LOADED_MACHINE > closing,
                "the undepthed bot read $opening us/turn before the block and $closing after, so " +
                    "nothing in this block is a measurement of anything",
            )
            assertTrue(
                matched * LOADED_MACHINE > control && control * LOADED_MACHINE > matched,
                "truncating at $HEADLINE_DEPTH costs $matched us/turn at its $allowance allowance " +
                    "against the undepthed bot's $control on ${side}x$side, which no equal-clock " +
                    "field could be behind",
            )
        }
    }

    // -- internals

    /**
     * What one turn of a search configured by [params] costs.
     *
     * Seated against a bot that is handed **no allowance at all**, so that what is being timed is one
     * search and not a round of two. Two searchers in one match makes the elapsed time the sum of
     * both, which is a number about the pairing rather than about either bot.
     */
    private fun microsPerTurn(params: BotParams): Long {
        var best = Long.MAX_VALUE

        repeat(TIMED_PASSES) {
            val match = HeadlessMatch(
                entries = listOf(uct, ShippedBots.entryOf(BotId("space"))),
                rows = SIZE,
                cols = SIZE,
                seed = SEED,
                budgetPerSlot = intArrayOf(BUDGET, 0),
                paramsPerSlot = listOf(params, BotParams.EMPTY),
            )

            val started = TimeSource.Monotonic.markNow()
            match.run()
            val elapsed = started.elapsedNow().inWholeMicroseconds

            // The fastest pass, not the mean: every source of noise here only ever adds time.
            val perTurn = elapsed / maxOf(match.decisions.count { it.id.index == 0 }, 1)
            if (perTurn < best) {
                best = perTurn
            }
        }

        return best
    }

    /** The median pass, for [AppraisalTape]'s reason — a fast pass is not noise and a minimum keeps it. */
    private fun median(tape: AppraisalTape, params: BotParams, budget: Int): Long =
        tape.time(uct, params, budget, APPRAISAL_PASSES).map { it.mean }.sorted()[APPRAISAL_PASSES / 2]

    private companion object {
        /** The shipped entry, configured per slot rather than fabricated per variant. */
        val uct: BotEntry = ShippedBots.entryOf(BotId("uct"))

        const val SIZE = 12
        const val SEED = 424_242L

        /** `RolloutTruncationTest.BUDGET`, which carries what this allowance can and cannot say. */
        const val BUDGET = 100

        /** Short, medium and long, spanning the range the idea could plausibly pay off over. */
        val DEPTHS = listOf(10, 25, 60)

        /** The depth `RolloutTruncationTest` plays its strength comparison at. */
        const val HEADLINE_DEPTH = 25

        /**
         * The three boards the shipped-allowance block is timed on.
         *
         * 8x8 was left out of the first two and has since been measured, because it is the board
         * `index.html` opens on and therefore the one a player meets. Read its row knowing what it
         * is: [AppraisalTape]'s line there is 47 turns against a 20x20's 210, so a reading is over a
         * fifth of the samples, and `RolloutPolicyBenchmark` records that as the wobbliest row of its own
         * table.
         */
        val SHIPPED_SIDES = listOf(8, 12, 20)

        /** `ThroughputBenchmark.APPRAISAL_PASSES`, for its reason. */
        const val APPRAISAL_PASSES = 5

        /** `RolloutPolicyBenchmark.WARMUPS`, measured there rather than guessed here. */
        const val WARMUPS = 4

        /** `RolloutPolicyBenchmark.LOADED_MACHINE`, and for its reason. */
        const val LOADED_MACHINE = 1.8

        /**
         * The allowance `rolloutDepth=25` buys the undepthed bot's [SHIPPED_BUDGET] of wall clock at.
         *
         * **This is the table the field in [UctBot.ROLLOUT_DEPTH] was played at**, and it is asserted
         * against the control above rather than left as arithmetic off the ratio, for
         * `RolloutPolicyBenchmark.EQUAL_CLOCK`'s reason: an allowance that has drifted turns an
         * equal-clock field back into an equal-allowance one and nothing in the field says so. The
         * ratio is a derived number with real spread; what is verified is this.
         *
         * From 1.05x at 8x8, 1.12x at 12x12 and 1.32x at 20x20 — median of three runs on the two
         * larger boards and of eight on the 8x8, which spread 1.04-1.08x. The 8x8 entry verifies at
         * 96-99% of the control's clock over three runs of the block above.
         */
        val EQUAL_CLOCK = mapOf(8 to 950, 12 to 890, 20 to 760)

        const val TIMED_PASSES = 3
    }
}
