@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package pw.binom.db.klmdb.korm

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
 * Файловые утилиты для Apple-таргетов в тестах ORM-модуля.
 *
 * Своя копия, а не переиспользование из `lmdb-kdatabase`: тестовые утилиты
 * модулей не протекают друг в друга через публичный API тестового source set
 * (в KMP это отдельный артефакт публикации).
 *
 * Причина появления ровно та же, что у адаптера: у Apple-таргетов нет
 * `actual` для `ormTestTempDir`, и `compileTestKotlinMacosArm64` падал на
 * «expect declaration has no actual declaration».
 */
internal actual fun ormTestTempDir(prefix: String): String {
    val base = getenv("TMPDIR")?.toKString() ?: "/tmp"
    val suffix = Random.nextLong(1L shl 32).toString(16)
    val path = "${base.trimEnd('/')}/$prefix-$suffix"
    mkdir(path, 0x1FFu)
    return path
}

internal actual fun ormTestDeleteDir(path: String) {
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
