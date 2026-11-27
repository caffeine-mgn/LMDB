package pw.binom.db.klmdb.kdatabase

import java.nio.file.Files
import java.nio.file.Path

internal actual fun testTempDir(prefix: String): String =
    Files.createTempDirectory(prefix).toAbsolutePath().toString()

internal actual fun testDeleteDir(path: String) {
    val root = Path.of(path)
    if (!Files.exists(root)) return
    runCatching {
        Files.walk(root).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.delete(it) } }
        }
    }
}
