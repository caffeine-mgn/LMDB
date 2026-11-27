@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package pw.binom.db.klmdb

import kotlinx.cinterop.pointed
import kotlinx.cinterop.toKString
import platform.posix.closedir
import platform.posix.getenv
import platform.posix.mkdir
import platform.posix.opendir
import platform.posix.readdir
import platform.posix.rmdir
import platform.posix.unlink
import platform.posix.errno
import kotlin.random.Random

/**
 * Временный каталог для POSIX-таргетов.
 *
 * Общий файл для linux, macos, ios, tvos, watchos и android native: набор
 * функций `platform.posix` у них одинаков. `mingwX64` в этот source set не
 * входит — там POSIX API нет, и тесты на нём не запускаются.
 *
 * Имя собирается вручную (`mkdir` + случайный хвост), а не через `mkdtemp`:
 * сигнатура последнего различается между таргетами, а в тестах случайного
 * хвоста достаточно.
 */
internal actual fun tempDir(prefix: String): String {
    val base = getenv("TMPDIR")?.toKString()
        ?: getenv("TMP")?.toKString()
        ?: "/tmp"
    val suffix = Random.nextLong(1L shl 32).toString(16)
    val path = "${base.trimEnd('/')}/$prefix-$suffix"
    val rc = mkdir(path, 0x1FFu) // 0777
    check(rc == 0) { "не удалось создать каталог $path (errno=$errno)" }
    return path
}

/**
 * Рекурсивное удаление каталога.
 *
 * `rm -rf` в native недоступен (и вызывать shell из библиотеки — плохая идея),
 * а `nftw` в Kotlin-биндингах неудобен. Поэтому свой обход: `opendir`/`readdir`,
 * для каждой записи — попытка `unlink`, при неудаче — рекурсия и `rmdir`.
 *
 * Ошибки глушатся: это уборка в тестах, и падать на ней значит маскировать
 * настоящую причину провала.
 */
internal actual fun deleteDir(path: String) {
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
            // unlink работает только для файлов; для каталога вернёт ошибку,
            // и тогда идём рекурсией.
            if (unlink(child) != 0) {
                deleteRecursive(child)
            }
        }
    } finally {
        closedir(dir)
    }
    rmdir(path)
}
