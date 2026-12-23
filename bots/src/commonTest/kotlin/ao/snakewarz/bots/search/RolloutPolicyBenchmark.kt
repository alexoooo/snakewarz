package ao.snakewarz.bots.search

import ao.snakewarz.botapi.knob.BotParams
import ao.snakewarz.botapi.registry.BotEntry
import ao.snakewarz.botapi.registry.BotFactory
import ao.snakewarz.botapi.registry.BotId
import ao.snakewarz.bots.AppraisalTape
import ao.snakewarz.bots.SHIPPED_BUDGET
import ao.snakewarz.bots.ShippedBots
import ao.snakewarz.bots.search.uct.UctBot
import ao.snakewarz.core.grid.Grid
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * What a rollout policy costs per turn: the clock half of the experiment [RolloutPolicyTest] is the
 * other half of, and where the reason there are two is written down.
 *
 * Prints like [ao.snakewarz.bots.ThroughputBenchmark] and is read the same way:
 *
 * ```
 * ./gradlew :bots:jvmBenchmark --tests '*RolloutPolicyBenchmark*'
 * ```
 *
 * ### Why this uses [AppraisalTape] rather than a match
 *
 * A policy changes how `uct` plays, so two policies play different games of different lengths against
 * the same opponent — and a µs/turn taken off a whole match then carries both. [AppraisalTape] holds
 * the line still by construction: the subject is seated at no slot, so every entrant is timed over
 * the same boards in the same order.
 *
 * **Every timed entrant here is [UctBot], and that is what makes the ratio survive the JVM.**
 * `ThroughputBenchmark` records its own cross-entrant sweep being unusable on this target — seven bot
 * classes through one `Bot.chooseMove` call site, agreeing pass to pass and wrong by 4–5x. A block of
 * one class does not have that problem, so the control is the default setting read **twice**, first
 * and last, which detects the machine moving under the block without putting a second receiver type
 * at the site the block is timed through. Reaching for a foreign entrant as the control was tried
 * first and is what produced the failure: `puct` read 779 then 625 µs/turn across one 8x8 block, a
 * 25% swing in the control itself.
 *
 * ### Read the control line before the table above it
 *
 * On a quiet machine the two control readings land within a few percent of each other and every
 * matched allowance lands within ten percent of them; that is what makes the block a measurement. The
 * assertions are an order of magnitude looser than that on purpose — a benchmark that fails when the
 * machine is busy is a benchmark everybody learns to ignore. So a block whose control pair is far apart has not *failed*; it has
 * measured the machine, and the answer is another run.
 */
class RolloutPolicyBenchmark {
    @Test
    fun `what a policy costs a turn is what its strength has to be read against`() {
        for (side in SIDES) {
            val tape = AppraisalTape(side, side)

            // Every setting several times before any of them is timed. The first passes are
            // interpreted on the JVM and the tiering is what the control below would otherwise read
            // as the machine drifting.
            repeat(WARMUPS) {
                for (value in RolloutPolicy.VALUES) {
                    tape.time(uct, paramsFor(value), SHIPPED_BUDGET, passes = 1)
                }
            }

            val opening = median(tape, BotParams.EMPTY, SHIPPED_BUDGET)
            val matched = mutableListOf<Long>()
            for (value in RolloutPolicy.VALUES) {
                val params = paramsFor(value)
                val allowance = equalClock(side, value)
                val mean = median(tape, params, SHIPPED_BUDGET)
                val atAllowance = median(tape, params, allowance)
                matched += atAllowance

                println(
                    "[bench] uct:${UctBot.ROLLOUT_POLICY.name}=$value ${side}x$side: " +
                        "$mean us/turn at $SHIPPED_BUDGET, $atAllowance us/turn at $allowance, " +
                        "over ${tape.appraisals} of ${tape.lineTurns} turns",
                )
            }
            val closing = median(tape, BotParams.EMPTY, SHIPPED_BUDGET)
            val control = (opening + closing) / 2

            println(
                "[bench] uct control ${side}x$side budget $SHIPPED_BUDGET: $opening then $closing us/turn, " +
                    "matched allowances ${matched.joinToString("/") { percentOf(it, control) }} of it",
            )

            assertTrue(
                closing * LOADED_MACHINE > opening && opening * LOADED_MACHINE > closing,
                "the default read $opening us/turn before the block and $closing after, so nothing " +
                    "in this block is a measurement of anything",
            )
            for (i in RolloutPolicy.VALUES.indices) {
                assertTrue(
                    matched[i] * LOADED_MACHINE > control && control * LOADED_MACHINE > matched[i],
                    "${RolloutPolicy.VALUES[i]} at its ${equalClock(side, RolloutPolicy.VALUES[i])} " +
                        "allowance costs ${matched[i]} us/turn against the default's $control on " +
                        "${side}x$side, which no equal-clock table could be behind",
                )
            }
        }
    }

    @Test
    fun `a prior at its swept weights is priced before anything is built on it`() {
        val block = sweptBlock()

        for (side in SIDES) {
            val tape = AppraisalTape(side, side)

            // Every subject several times before any of them is timed, for the reason the block
            // above gives: the first passes are interpreted and the tiering would read as drift.
            repeat(WARMUPS) {
                for ((_, entry) in block) {
                    tape.time(entry, BotParams.EMPTY, SHIPPED_BUDGET, passes = 1)
                }
            }

            val opening = median(tape, block[UNIFORM_SEAT].second, SHIPPED_BUDGET)
            val figures = block.map { median(tape, it.second, SHIPPED_BUDGET) }
            val closing = median(tape, block[UNIFORM_SEAT].second, SHIPPED_BUDGET)
            val control = (opening + closing) / 2

            for (i in block.indices) {
                println(
                    "[bench] uct rollout ${block[i].first} ${side}x$side: ${figures[i]} us/turn at " +
                        "$SHIPPED_BUDGET, ${percentOf(figures[i], control)} of the uniform control, " +
                        "over ${tape.appraisals} of ${tape.lineTurns} turns",
                )
            }
            println(
                "[bench] uct rollout control ${side}x$side budget $SHIPPED_BUDGET: " +
                    "$opening then $closing us/turn",
            )

            assertTrue(
                closing * LOADED_MACHINE > opening && opening * LOADED_MACHINE > closing,
                "the uniform rollout read $opening us/turn before the block and $closing after, so " +
                    "nothing in this block is a measurement of anything",
            )
            assertTrue(
                figures[SWEPT_SEAT] > figures[UNIFORM_SEAT],
                "the swept prior read ${figures[SWEPT_SEAT]} us/turn against a uniform draw's " +
                    "${figures[UNIFORM_SEAT]} on ${side}x$side, so the weights are not reaching it",
            )
        }
    }

    // -- internals

    /** The median pass, for [AppraisalTape]'s reason — a fast pass is not noise and a minimum keeps it. */
    private fun median(tape: AppraisalTape, params: BotParams, budget: Int): Long =
        tape.time(uct, params, budget, PASSES).map { it.mean }.sorted()[PASSES / 2]

    private fun median(tape: AppraisalTape, subject: BotEntry, budget: Int): Long =
        tape.time(subject, BotParams.EMPTY, budget, PASSES).map { it.mean }.sorted()[PASSES / 2]

    /**
     * The three rollouts the swept-prior block times, in cost order, each as its own [BotEntry].
     *
     * Built through [UctBot.withRolloutPolicy] rather than off `rolloutPolicy=`, because the third
     * of them is not a value that knob offers — see that function. All three are the same class, so
     * the timed call site stays monomorphic; only the policy object differs.
     */
    private fun sweptBlock(): List<Pair<String, BotEntry>> = listOf(
        "uniform" to seat("uct-uniform") { RolloutPolicy(RolloutPolicy.UNIFORM, it) },
        "prior" to seat("uct-prior") { RolloutPolicy(RolloutPolicy.PRIOR, it) },
        "prior swept" to seat("uct-prior-swept") { SweptPrior.on(it) },
    )

    private fun seat(slug: String, policy: (Grid) -> RolloutPolicy): BotEntry =
        BotEntry(BotId(slug), slug, BotFactory { setup -> UctBot.withRolloutPolicy(setup, policy(setup.grid)) })

    private fun equalClock(side: Int, value: String): Int =
        EQUAL_CLOCK[side to value] ?: error("no equal-clock allowance for $value on ${side}x$side")

    private fun paramsFor(value: String): BotParams =
        BotParams(mapOf(UctBot.ROLLOUT_POLICY.name to value))

    private fun percentOf(figure: Long, reference: Long): String = "${figure * 100 / reference}%"

    private companion object {
        val uct: BotEntry = ShippedBots.entryOf(BotId("uct"))

        /** The three sizes every field on the 2026-07-29 agenda was played at. */
        val SIDES = listOf(8, 12, 20)

        /** Where the uniform draw sits in the swept-prior block, and where the swept prior does. */
        const val UNIFORM_SEAT = 0
        const val SWEPT_SEAT = 2

        /** `ThroughputBenchmark.APPRAISAL_PASSES`, for its reason. */
        const val PASSES = 5

        /**
         * Passes of every setting before any of them is timed.
         *
         * Four rather than one, and measured rather than guessed: at one the default's two readings
         * came back 15% apart on the 8x8, which is the tiering finishing inside the timed block and
         * is indistinguishable from the machine drifting.
         */
        const val WARMUPS = 4

        /**
         * The allowance each setting buys the default's [SHIPPED_BUDGET] of wall clock at, per board.
         *
         * **This is the table a field between these settings has to be played at.** An allowance is
         * counted in evaluations and every entry of `EvaluationCost` is `1`, so a dearer rollout buys
         * the same thousand iterations and pays for them in time nobody charged it — a batch at an
         * equal allowance is therefore a handicap match in the policy's favour and says nothing about
         * strength. [RolloutPolicy] carries the ratios these are the reciprocal of.
         *
         * Derived from three runs and then *asserted* rather than left as arithmetic, because the
         * failure it guards against is silent: an allowance that has drifted turns an equal-clock
         * field back into an equal-allowance one and nothing in the field says so.
         *
         * **The 8x8 row is the weak one.** Its line is 47 turns where the 20x20's is 210, so a
         * reading there is over a fifth of the samples, and the three runs behind it spread 1.38x to
         * 1.62x where the two larger boards agreed to within 2%.
         */
        val EQUAL_CLOCK: Map<Pair<Int, String>, Int> = mapOf(
            (8 to RolloutPolicy.UNIFORM) to SHIPPED_BUDGET,
            (8 to RolloutPolicy.LIBERTY) to 690,
            (8 to RolloutPolicy.PRIOR) to 645,
            (12 to RolloutPolicy.UNIFORM) to SHIPPED_BUDGET,
            (12 to RolloutPolicy.LIBERTY) to 585,
            (12 to RolloutPolicy.PRIOR) to 545,
            (20 to RolloutPolicy.UNIFORM) to SHIPPED_BUDGET,
            (20 to RolloutPolicy.LIBERTY) to 535,
            (20 to RolloutPolicy.PRIOR) to 500,
        )

        /**
         * How far a figure may sit from the control before this stops being a benchmark at all.
         *
         * **Deliberately far looser than what the table is read at**, for
         * [ao.snakewarz.bots.ThroughputBenchmark]'s stated reason: a benchmark that fails when the machine
         * is busy teaches everyone to ignore it. A tight bound was tried and it failed exactly there
         * and nowhere else.
         *
         * So the assertions catch a regression nobody could argue with, and the **printed figures**
         * are what a decision is made from. What to read is in the test's own KDoc: the control pair
         * within a few percent, and the matched allowances within ten of it.
         */
        const val LOADED_MACHINE = 1.8
    }
}
