@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package pw.binom.db.klmdb

import kotlin.random.Random
import platform.posix.mkdir
import platform.posix.getenv
import kotlinx.cinterop.toKString

/**
 * Временный каталог для mingw-таргета.
 *
 * На mingw POSIX API нет, поэтому общий `posixTest` сюда не подходит. Тесты на
 * этом таргете **не запускаются** (нет windows-рантайма на хосте сборки), но
 * они компилируются — значит `actual` обязан быть, иначе падает вся сборка.
 *
 * Реализация намеренно минимальная: создать каталог и вернуть путь. Уборки
 * нет — на не запускаемом таргете она всё равно не выполнится.
 */
internal actual fun tempDir(prefix: String): String {
    val base = getenv("TEMP")?.toKString() ?: "."
    val suffix = Random.nextLong(1L shl 32).toString(16)
    val path = "$base\\$prefix-$suffix"
    mkdir(path)
    return path
}

internal actual fun deleteDir(path: String) {
    // Не запускается: см. комментарий к tempDir.
}
