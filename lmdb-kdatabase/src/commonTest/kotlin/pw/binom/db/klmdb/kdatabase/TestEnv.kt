package pw.binom.db.klmdb.kdatabase

/**
 * Временный каталог для тестов адаптера.
 *
 * Реализации — на JVM и linuxX64: другие таргеты модуля объявлены ради
 * резолвинга зависимостей, тестов на них нет (нет рантайма на этой машине).
 */
internal expect fun testTempDir(prefix: String): String

internal expect fun testDeleteDir(path: String)
