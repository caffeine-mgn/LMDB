package pw.binom.db.klmdb.korm

import java.nio.file.Files
import java.nio.file.Path

internal actual fun ormTestTempDir(prefix: String): String =
    Files.createTempDirectory(prefix).toAbsolutePath().toString()

internal actual fun ormTestDeleteDir(path: String) {
    val root = Path.of(path)
    if (!Files.exists(root)) return
    runCatching {
        Files.walk(root).use { s ->
            s.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.delete(it) } }
        }
    }
}
