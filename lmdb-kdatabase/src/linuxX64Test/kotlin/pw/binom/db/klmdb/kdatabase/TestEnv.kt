@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package pw.binom.db.klmdb.kdatabase

import kotlinx.cinterop.pointed
import kotlinx.cinterop.toKString
import platform.posix.closedir
import platform.posix.getenv
import platform.posix.mkdir
import platform.posix.opendir
import platform.posix.readdir
import platform.posix.rmdir
import platform.posix.unlink
import kotlin.random.Random

/**
 * Временный каталог для native-тестов адаптера.
 *
 * Своя копия, а не переиспользование из `:lmdb` test-fixtures: тестовые
 * утилиты двух модулей не должны протекать друг в друга через публичный API
 * тестового source set (в KMP это отдельный артефакт публикации).
 */
internal actual fun testTempDir(prefix: String): String {
    val base = getenv("TMPDIR")?.toKString() ?: "/tmp"
    val suffix = Random.nextLong(1L shl 32).toString(16)
    val path = "${base.trimEnd('/')}/$prefix-$suffix"
    mkdir(path, 0x1FFu)
    return path
}

internal actual fun testDeleteDir(path: String) {
    deleteRecursive(path)
}

private fun deleteRecursive(path: String) {
    val dir = opendir(path) ?: return
    try {
        while (true) {
            val entry = readdir(dir) ?: break
            val name = entry.pointed.d_name.toKString()
            if (name == "." || name == "..") continue
            val child = "$path/$name"
            if (unlink(child) != 0) deleteRecursive(child)
        }
    } finally {
        closedir(dir)
    }
    rmdir(path)
}
