package pw.binom.db.klmdb

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Базовые операции: запись, чтение, удаление, версия.
 *
 * Тесты общие (`commonTest`), поэтому гоняются и на JVM через JNI, и на
 * linuxX64 через cinterop. Один и тот же сценарий, две разные дороги в C —
 * именно это и надо проверить: что обе реализации ведут себя одинаково.
 *
 * Каталог БД — во временном каталоге, уникальный на тест: параллельные тесты
 * не должны видеть чужие данные. Чистка — в [AfterTest]: LMDB держит файлы
 * открытыми, и без закрытия окружения удаление на Windows упадёт.
 */
class LmdbBasicTest {

    private lateinit var dir: String
    private lateinit var env: LmdbEnv

    @BeforeTest
    fun setUp() {
        dir = tempDir("klmdb-basic")
        env = LmdbEnv.open(LmdbConfig(path = dir, mapSize = 8L * 1024 * 1024))
    }

    @AfterTest
    fun tearDown() {
        env.close()
        deleteDir(dir)
    }

    @Test
    fun versionIsReported() {
        val v = LmdbNative.version()
        assertTrue(v.isNotBlank(), "версия LMDB пустая")
        assertTrue(v.contains("LMDB"), "неожиданная версия: $v")
    }

    @Test
    fun putAndGetRoundTrip() {
        val db = env.database("users")
        val key = "porfiry".encodeToByteArray()
        val value = "следователь".encodeToByteArray()

        env.write { txn ->
            assertTrue(txn.put(db, key, value), "первая запись должна пройти")
        }

        val read = env.read { txn -> txn.get(db, key) }
        assertNotNull(read)
        assertContentEquals(value, read)
    }

    @Test
    fun missingKeyReturnsNull() {
        val db = env.database("users")
        val read = env.read { txn -> txn.get(db, "нет-такого".encodeToByteArray()) }
        assertNull(read, "отсутствующий ключ должен давать null, а не исключение")
    }

    @Test
    fun emptyValueIsDistinctFromMissing() {
        // Пустое значение — легальная запись. Проверяем, что оно не путается
        // с отсутствием ключа: иначе «пустая строка» и «нет строки» станут
        // одним состоянием, что для KV-хранилища неверно.
        val db = env.database("users")
        val key = "empty".encodeToByteArray()
        env.write { txn -> txn.put(db, key, ByteArray(0)) }

        val read = env.read { txn -> txn.get(db, key) }
        assertNotNull(read, "ключ с пустым значением существует")
        assertEquals(0, read.size)
    }

    @Test
    fun binaryKeysAndValuesSurvive() {
        // Ключ — не текст: 8 байт big-endian числа. LMDB хранит байты, и
        // любая попытка «привести к строке» сломала бы сортировку.
        val db = env.database("bin", integerKeys = true)
        val key = ByteArray(8) { (it * 7).toByte() }
        val value = ByteArray(1024) { (it % 251).toByte() }

        env.write { txn -> txn.put(db, key, value) }
        val read = env.read { txn -> txn.get(db, key) }
        assertNotNull(read)
        assertContentEquals(value, read)
    }

    @Test
    fun overwriteReplacesValue() {
        val db = env.database("users")
        val key = "k".encodeToByteArray()

        env.write { txn -> txn.put(db, key, "первое".encodeToByteArray()) }
        env.write { txn -> txn.put(db, key, "второе".encodeToByteArray()) }

        val read = env.read { txn -> txn.get(db, key) }
        assertNotNull(read)
        assertEquals("второе", read.decodeToString())
    }

    @Test
    fun noOverwriteReportsConflict() {
        val db = env.database("users")
        val key = "k".encodeToByteArray()

        val first = env.write { txn ->
            txn.put(db, key, "первое".encodeToByteArray(), noOverwrite = true)
        }
        val second = env.write { txn ->
            txn.put(db, key, "второе".encodeToByteArray(), noOverwrite = true)
        }

        assertTrue(first)
        assertFalse(second, "noOverwrite должен вернуть false, а не бросить")
        val read = env.read { txn -> txn.get(db, key) }
        assertEquals("первое", read?.decodeToString(), "значение не должно меняться")
    }

    @Test
    fun deleteRemovesKey() {
        val db = env.database("users")
        val key = "k".encodeToByteArray()
        env.write { txn -> txn.put(db, key, "v".encodeToByteArray()) }

        val deleted = env.write { txn -> txn.delete(db, key) }
        assertTrue(deleted)

        val again = env.write { txn -> txn.delete(db, key) }
        assertFalse(again, "повторное удаление — false, а не ошибка")

        assertNull(env.read { txn -> txn.get(db, key) })
    }

    @Test
    fun containsWorks() {
        val db = env.database("users")
        val key = "k".encodeToByteArray()
        env.write { txn -> txn.put(db, key, "v".encodeToByteArray()) }

        assertTrue(env.read { txn -> txn.contains(db, key) })
        assertFalse(env.read { txn -> txn.contains(db, "нет".encodeToByteArray()) })
    }

    @Test
    fun abortRollsBack() {
        val db = env.database("users")
        val key = "k".encodeToByteArray()

        val txn = env.begin(readOnly = false)
        txn.put(db, key, "не должно сохраниться".encodeToByteArray())
        txn.abort()

        assertNull(
            env.read { tx -> tx.get(db, key) },
            "после abort записи быть не должно",
        )
    }

    @Test
    fun exceptionInWriteBlockRollsBack() {
        val db = env.database("users")
        val key = "k".encodeToByteArray()

        assertFailsWith<IllegalStateException> {
            env.write { txn ->
                txn.put(db, key, "мусор".encodeToByteArray())
                error("бизнес-ошибка")
            }
        }

        assertNull(
            env.read { tx -> tx.get(db, key) },
            "исключение в блоке обязано откатывать транзакцию",
        )
    }

    @Test
    fun dataSurvivesReopen() {
        // Главная проверка персистентности: закрыть окружение, открыть заново
        // и прочитать. Если бы коммит не доходил до файла, тест бы упал.
        val db = env.database("users")
        val key = "k".encodeToByteArray()
        env.write { txn -> txn.put(db, key, "сохранено".encodeToByteArray()) }

        env.close()
        env = LmdbEnv.open(LmdbConfig(path = dir, mapSize = 8L * 1024 * 1024))

        val db2 = env.database("users")
        val read = env.read { txn -> txn.get(db2, key) }
        assertEquals("сохранено", read?.decodeToString())
    }

    @Test
    fun statCountsEntries() {
        val db = env.database("users")
        env.write { txn ->
            for (i in 1..10) {
                txn.put(db, "key$i".encodeToByteArray(), "v$i".encodeToByteArray())
            }
        }

        // Считаем записи конкретной базы: env.stat() отдаёт статистику главной
        // (безымянной) базы, а записи лежат в именованной — там своё B-дерево.
        val stat = db.stat()
        assertEquals(10, stat.entries, "ожидали ровно 10 записей")
        assertTrue(stat.pageSize > 0, "размер страницы должен быть положительным")
        assertTrue(stat.depth >= 1, "глубина дерева минимум 1")
    }

    @Test
    fun infoReportsMapSize() {
        val info = env.info()
        assertEquals(8L * 1024 * 1024, info.mapSize)
        assertTrue(info.maxReaders > 0)
    }

    @Test
    fun multipleDatabasesAreIsolated() {
        val a = env.database("a")
        val b = env.database("b")
        val key = "same".encodeToByteArray()

        env.write { txn ->
            txn.put(a, key, "из-a".encodeToByteArray())
            txn.put(b, key, "из-b".encodeToByteArray())
        }

        assertEquals("из-a", env.read { txn -> txn.get(a, key) }?.decodeToString())
        assertEquals("из-b", env.read { txn -> txn.get(b, key) }?.decodeToString())
    }

    @Test
    fun closeIsIdempotent() {
        env.close()
        env.close()
        assertFalse(env.isOpen)
    }

    @Test
    fun operationAfterCloseFails() {
        env.close()
        assertFailsWith<IllegalStateException> { env.database("x") }
    }
}
