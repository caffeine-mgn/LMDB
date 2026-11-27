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
 * Файловые утилиты для Apple-таргетов (macos/ios/tvos/watchos).
 *
 * ## Почему отдельный source set, а не `nativeTest`
 *
 * `linuxX64Test` с POSIX-кодом уже есть, но Apple-таргеты его не видят: у
 * каждого таргета свой тестовый source set. Без этого файла
 * `:lmdb-kdatabase:compileTestKotlinMacosArm64` падал с
 *
 *   The 'expect' declaration 'testTempDir' has no 'actual' declaration
 *   in module '<commonTest> for Native'
 *
 * — то есть macOS-джоба CI не могла даже скомпилировать тесты адаптера.
 * На Linux этого не видно: там `actual` есть.
 *
 * ## Почему код тот же, что в linuxX64Test
 *
 * `platform.posix` на Darwin даёт те же `mkdir`/`opendir`/`readdir`/`unlink`.
 * Один в один переписывать нечего — разница только в `TMPDIR`, который на
 * macOS тоже задан.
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
