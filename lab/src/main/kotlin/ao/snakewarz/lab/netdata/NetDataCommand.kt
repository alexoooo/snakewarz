package ao.snakewarz.lab.netdata

import ao.snakewarz.botapi.registry.BotRegistry
import ao.snakewarz.core.random.SplitMix64
import ao.snakewarz.lab.LabCommand
import ao.snakewarz.lab.log.MatchLog
import ao.snakewarz.match.replay.MatchRecord
import ao.snakewarz.match.replay.ReplayCodec
import ao.snakewarz.match.tournament.Contestant
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.io.path.createDirectories
import kotlin.io.path.outputStream
import kotlin.io.path.writeText

/**
 * Turns one logged batch into arrays a trainer outside this repository can map.
 *
 * With no expert it writes `games.bin` and `positions.bin`. With one it writes `choices.bin`: every
 * legal move at a sample of positions, marked with the one the expert would play. The layouts are in
 * [PositionRecord], [walkGame] and [moveChoicesOf]; `shape.txt` carries the geometry and the counts.
 *
 * Games are numbered in log order and written in that order whatever the thread count, so the same
 * batch always produces the same bytes.
 */
internal class NetDataCommand(
    val logDirectory: Path,
    val out: Path,
    val stride: Int,
    val seed: Long,
    val threads: Int,
    val expert: Contestant?,
    val choicesPerGame: Int,
) : LabCommand {
    override fun run(registry: BotRegistry, log: (String) -> Unit) {
        val records = MatchLog(logDirectory).replays().values.map { ReplayCodec.decode(it) }
        require(records.isNotEmpty()) { "no replays under $logDirectory -- the batch needs --replays all" }
        val setup = records[0].setup
        require(records.all { it.setup.rows == setup.rows && it.setup.cols == setup.cols && it.setup.slotCount == 2 }) {
            "one file holds one geometry and two snakes, and $logDirectory mixes them"
        }
        out.createDirectories()

        val shape = "${setup.rows} ${setup.cols} ${records.size}"
        if (expert == null) {
            writeGames(records, shape, log)
        } else {
            writeChoices(records, shape, expert, registry, log)
        }
    }

    override fun toString(): String = "NetData($logDirectory -> $out)"

    private fun writeGames(records: List<MatchRecord>, shape: String, log: (String) -> Unit) {
        var kept = 0
        out.resolve("games.bin").outputStream().buffered().use { games ->
            out.resolve("positions.bin").outputStream().buffered().use { positions ->
                inOrder(records) { game, record -> walkGame(record, game, stride, offsetOf(game)) }.forEach {
                    games.write(it.summary)
                    positions.write(it.positions)
                    kept += it.kept
                }
            }
        }
        out.resolve("shape.txt").writeText("$shape $kept\n")
        log("[net-data] $kept positions from ${records.size} games, ${records[0].setup.rows}x${records[0].setup.cols}")
    }

    private fun writeChoices(
        records: List<MatchRecord>,
        shape: String,
        expert: Contestant,
        registry: BotRegistry,
        log: (String) -> Unit,
    ) {
        val entry = checkNotNull(registry[expert.bot]) { "no such expert: ${expert.bot}" }
        var decisions = 0
        out.resolve("choices.bin").outputStream().buffered().use { choices ->
            inOrder(records) { game, record ->
                moveChoicesOf(record, game, targetsOf(game, record.moves.size), expert, entry)
            }.forEach {
                choices.write(it.bytes)
                decisions += it.decisions
            }
        }
        out.resolve("choices.txt").writeText("$shape $decisions\n")
        log("[net-data] $decisions decisions from ${records.size} games")
    }

    private fun offsetOf(game: Int): Int = SplitMix64(seed + game).nextInt(stride)

    private fun targetsOf(game: Int, moves: Int): Set<Int> {
        val rng = SplitMix64(seed + game)
        return List(choicesPerGame) { rng.nextInt(moves) }.toSet()
    }

    /** Runs [work] over every record on [threads] threads and hands the answers back in log order. */
    private fun <T> inOrder(records: List<MatchRecord>, work: (Int, MatchRecord) -> T): Sequence<T> = sequence {
        val pool = Executors.newFixedThreadPool(threads)
        try {
            val waiting = ArrayDeque<Future<T>>()
            for ((game, record) in records.withIndex()) {
                waiting.addLast(pool.submit(Callable { work(game, record) }))
                if (waiting.size > threads * 2) {
                    yield(waiting.removeFirst().get())
                }
            }
            while (waiting.isNotEmpty()) {
                yield(waiting.removeFirst().get())
            }
        } finally {
            pool.shutdownNow()
        }
    }

    internal companion object {
        /** Consecutive positions differ by a move and share a result, so most of them teach nothing. */
        const val DEFAULT_STRIDE: Int = 11
        const val DEFAULT_CHOICES: Int = 10
    }
}
