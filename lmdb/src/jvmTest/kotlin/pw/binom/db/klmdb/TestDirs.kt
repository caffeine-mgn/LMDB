package pw.binom.db.klmdb

import java.nio.file.Files
import java.nio.file.Path

internal actual fun tempDir(prefix: String): String {
    val dir = Files.createTempDirectory(prefix)
    return dir.toAbsolutePath().toString()
}

internal actual fun deleteDir(path: String) {
    val root = Path.of(path)
    if (!Files.exists(root)) return
    runCatching {
        Files.walk(root).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.delete(it) } }
        }
    }
}
