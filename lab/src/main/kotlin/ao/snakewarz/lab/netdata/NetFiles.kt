package ao.snakewarz.lab.netdata

import ao.snakewarz.bots.search.net.BoardNetWeights
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.name

/**
 * Trained networks waiting under `.lab/net`, beside the match log and ignored by git for its reason.
 *
 * A file is four little-endian ints, the shape, then every weight as a little-endian float in
 * [BoardNetWeights]' order. Its name without the extension is what an entrant calls it.
 */
internal object NetFiles {
    private val directory: Path = Path.of(".lab", "net")
    private val loaded = ConcurrentHashMap<String, BoardNetWeights>()

    /** Every network present, sorted so the registry's order does not depend on the file system. */
    fun names(): List<String> {
        if (!Files.isDirectory(directory)) {
            return emptyList()
        }
        return Files.list(directory).use { files ->
            files.map { it.name }.filter { it.endsWith(EXTENSION) }.map { it.removeSuffix(EXTENSION) }.sorted().toList()
        }
    }

    fun read(name: String): BoardNetWeights =
        loaded.computeIfAbsent(name) { decode(Files.readAllBytes(directory.resolve(it + EXTENSION))) }

    fun decode(bytes: ByteArray): BoardNetWeights {
        require(bytes.size > HEADER_BYTES && bytes.size % Float.SIZE_BYTES == 0) {
            "a network file is a shape and then floats, was ${bytes.size} bytes"
        }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val width = buffer.getInt()
        val fineBlocks = buffer.getInt()
        val coarseWidth = buffer.getInt()
        val coarseBlocks = buffer.getInt()
        val values = FloatArray(buffer.remaining() / Float.SIZE_BYTES)
        buffer.asFloatBuffer().get(values)
        return BoardNetWeights(width, fineBlocks, coarseWidth, coarseBlocks, values)
    }

    private const val EXTENSION = ".bin"
    private const val HEADER_BYTES = 4 * Int.SIZE_BYTES
}
