package ao.snakewarz.bots.search.net

import ao.snakewarz.botapi.Bot
import ao.snakewarz.botapi.BotSetup
import ao.snakewarz.botapi.Decision
import ao.snakewarz.botapi.Turn
import ao.snakewarz.botapi.knob.BotKnob
import ao.snakewarz.bots.search.AlphaBetaBot
import ao.snakewarz.bots.search.puct.MovePrior
import ao.snakewarz.bots.search.puct.PuctBot
import ao.snakewarz.bots.search.puct.PuctTree
import ao.snakewarz.bots.search.puct.TempoOwnership
import ao.snakewarz.bots.search.puct.outcomeValues
import ao.snakewarz.core.grid.Direction
import ao.snakewarz.core.grid.DirectionSet

/**
 * A few looks by a network that sees the whole board, checked by [AlphaBetaBot] for tactics.
 *
 * P3 of the 2026-12-22 research agenda. It plays only in `:lab`, and its id and knobs are not released.
 *
 * The turn's allowance goes to [AlphaBetaBot.appraiseMoves], which searches every move on its own and
 * scores it. A move it proves lost is struck out and a move it proves won is played. What is left goes to
 * the network: [CALLS] positions, first the one after each move and then the most promising lines through
 * a [PuctTree]. The move with the best network average plus [TACTICS] times the search's score is played.
 *
 * Two snakes only. Any other match, and with [HANDOFF] any game whose snakes can no longer meet, is
 * [AlphaBetaBot]'s outright.
 */
internal class BoardNetBot(setup: BotSetup, weights: BoardNetWeights) : Bot {
    private val calls = CALLS.read(setup.params)
    private val tactics = TACTICS.read(setup.params)
    private val exploration = CPUCT.read(setup.params)
    private val handoff = HANDOFF.read(setup.params)

    private val searcher = AlphaBetaBot(setup)
    private val duel = setup.opponentCount == 1
    private val self = setup.self.index
    private val net = if (duel) BoardNet(setup.grid, weights) else null
    private val space = if (duel && handoff) TempoOwnership(setup.grid, SLOTS) else null

    private val tree = PuctTree(maxNodes = MAX_NODES)
    private val path = IntArray(MAX_NODES)
    private val values = DoubleArray(SLOTS)
    private val priors = DoubleArray(Direction.entries.size)
    private val margins = DoubleArray(Direction.entries.size)
    private val policy = MovePrior(
        setup.grid,
        PuctBot.PRIOR_LIBERTY.default,
        PuctBot.PRIOR_PINCH.default,
        PuctBot.PRIOR_WALL.default,
        PuctBot.PRIOR_TAIL.default,
        PuctBot.PRIOR_TEMPERATURE.default,
    )

    override fun chooseMove(turn: Turn): Decision {
        val legal = turn.legalMoves
        if (!duel || legal.size < 2 || isSettled(turn)) {
            return searcher.chooseMove(turn)
        }

        searcher.appraiseMoves(turn, margins)
        var open = DirectionSet.EMPTY
        var strongest = legal.nth(0)
        for (i in 0 until legal.size) {
            val direction = legal.nth(i)
            if (margins[direction.ordinal] > margins[strongest.ordinal]) {
                strongest = direction
            }
            if (!AlphaBetaBot.isLost(margins[direction.ordinal])) {
                open += direction
            }
        }
        if (open.size < 2 || AlphaBetaBot.isWon(margins[strongest.ordinal])) {
            return Decision.Move(strongest)
        }

        look(turn, open)
        return Decision.Move(bestOf(open))
    }

    override fun toString(): String = "BoardNetBot($net, calls=$calls, tactics=$tactics)"

    // -- internals

    private fun isSettled(turn: Turn): Boolean {
        val space = space ?: return false
        space.measure(turn.board)
        return space.isolated(self)
    }

    /** Spends [calls] on the tree under [open], every move once before any line is deepened. */
    private fun look(turn: Turn, open: DirectionSet) {
        tree.reset()
        policy.into(turn.board, turn.self, open, priors)
        tree.open(PuctTree.ROOT, open, priors)
        for (call in 0 until maxOf(calls, open.size)) {
            descend(turn, if (call < open.size) open.nth(call) else null)
        }
    }

    private fun descend(turn: Turn, forced: Direction?) {
        val playout = turn.scratch.playout(FREE)
        var node = PuctTree.ROOT
        var depth = 0
        path[depth++] = node

        while (true) {
            val mover = playout.toAct
            val direction = if (node == PuctTree.ROOT && forced != null) {
                forced
            } else {
                tree.selectPuct(node, exploration, PuctBot.FIRST_PLAY)
            }
            playout.advance(direction)
            val result = playout.outcome
            val child = tree.childOrCreate(node, direction, mover)
            if (child != PuctTree.NO_NODE) {
                path[depth++] = child
            }

            if (result != null) {
                outcomeValues(result, SLOTS, values)
                break
            }
            if (child == PuctTree.NO_NODE || !tree.isOpen(child)) {
                val next = playout.toAct
                if (child != PuctTree.NO_NODE) {
                    val moves = playout.board.legalMoves(next)
                    policy.into(playout.board, next, moves, priors)
                    tree.open(child, moves, priors)
                }
                val chance = checkNotNull(net).chanceOf(playout.board, next.index)
                values[next.index] = chance
                values[1 - next.index] = 1.0 - chance
                break
            }
            node = child
        }

        for (i in 0 until depth) {
            tree.record(path[i], values)
        }
    }

    /**
     * The best move by both opinions at once.
     *
     * By average rather than by visits, which is what a tree this small can support: with eight looks
     * over three moves the visit counts are mostly the order the moves were tried in.
     */
    private fun bestOf(open: DirectionSet): Direction {
        var best = open.nth(0)
        var top = Double.NEGATIVE_INFINITY
        for (i in 0 until open.size) {
            val direction = open.nth(i)
            val seen = tree.averageOf(tree.childOf(PuctTree.ROOT, direction))
            val score = seen + tactics * margins[direction.ordinal] / 2.0
            if (score > top) {
                top = score
                best = direction
            }
        }
        return best
    }

    internal companion object {
        val SEARCH = BotKnob.Search(min = 0, max = 100_000, step = 100)

        val CALLS = BotKnob.Integer(
            name = "calls",
            label = "Looks",
            help = "Positions the network judges each turn. Never fewer than one for each open move.",
            default = 3,
            min = 1,
            max = 1_000,
        )

        val TACTICS = BotKnob.Decimal(
            name = "tactics",
            label = "Tactics",
            help = "How much the search's score counts beside the network's. Forced wins and losses always count.",
            default = 0.0,
            min = 0.0,
            max = 100.0,
            step = 0.25,
        )

        val CPUCT = BotKnob.Decimal(
            name = "cpuct",
            label = "Exploration",
            help = "Higher spreads the network's looks over more lines.",
            default = 0.5,
            min = 0.0,
            max = 10.0,
            step = 0.1,
        )

        val HANDOFF = BotKnob.Flag(
            name = "handoff",
            label = "Hand off",
            help = "Leave a game to alpha-beta once the snakes can no longer meet.",
            default = false,
        )

        val KNOBS: List<BotKnob> = listOf(SEARCH, CALLS, TACTICS, CPUCT, HANDOFF)

        private const val SLOTS = 2
        private const val FREE = 0

        /** One node a call at most, and the root. */
        private const val MAX_NODES = 1_024
    }
}
