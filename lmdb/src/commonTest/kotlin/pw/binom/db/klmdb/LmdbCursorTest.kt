package pw.binom.db.klmdb

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Курсор: обход, диапазоны, дубли.
 *
 * ## Почему это отдельный набор
 *
 * `get` проверяет попадание по ключу, но всё, ради чего LMDB ставят вместо
 * HashMap, живёт в курсоре: **ключи отсортированы**, и по ним можно идти
 * вперёд, назад и с произвольной точки. Если сортировка сломается (например,
 * из-за того, что ключ где-то превратили в строку), сломается и диапазонный
 * поиск — а он основной способ читать из LMDB.
 */
class LmdbCursorTest {

    private lateinit var dir: String
    private lateinit var env: LmdbEnv
    private lateinit var db: LmdbDatabase

    @BeforeTest
    fun setUp() {
        dir = tempDir("klmdb-cursor")
        env = LmdbEnv.open(LmdbConfig(path = dir, mapSize = 8L * 1024 * 1024))
        db = env.database("items")

        env.write { txn ->
            // Специально не по алфавиту: курсор обязан вернуть по порядку.
            for (k in listOf("delta", "alpha", "charlie", "bravo", "echo")) {
                txn.put(db, k.encodeToByteArray(), "v-$k".encodeToByteArray())
            }
        }
    }

    @AfterTest
    fun tearDown() {
        env.close()
        deleteDir(dir)
    }

    private fun keysFrom(env: LmdbEnv, block: (LmdbCursor) -> List<String>): List<String> =
        env.read { txn ->
            txn.cursor(db).use { cur -> block(cur) }
        }

    @Test
    fun forwardIterationIsSorted() {
        val keys = keysFrom(env) { cur ->
            cur.entries().map { it.key.decodeToString() }.toList()
        }
        assertEquals(
            listOf("alpha", "bravo", "charlie", "delta", "echo"),
            keys,
            "курсор обязан идти по возрастанию ключей",
        )
    }

    @Test
    fun backwardIterationIsReverseSorted() {
        val keys = keysFrom(env) { cur ->
            cur.entries(from = LmdbConstants.MDB_LAST, forward = false)
                .map { it.key.decodeToString() }
                .toList()
        }
        assertEquals(
            listOf("echo", "delta", "charlie", "bravo", "alpha"),
            keys,
            "обратный обход — точно обратный порядок",
        )
    }

    @Test
    fun firstAndLast() {
        env.read { txn ->
            txn.cursor(db).use { cur ->
                assertEquals("alpha", cur.first()?.key?.decodeToString())
                assertEquals("echo", cur.last()?.key?.decodeToString())
            }
        }
    }

    @Test
    fun seekFindsExactKey() {
        env.read { txn ->
            txn.cursor(db).use { cur ->
                val found = cur.seek("charlie".encodeToByteArray())
                assertNotNull(found)
                assertEquals("charlie", found.key.decodeToString())
                assertContentEquals("v-charlie".encodeToByteArray(), found.value)

                assertNull(cur.seek("нет-такого".encodeToByteArray()))
            }
        }
    }

    @Test
    fun seekRangeFindsNextGreaterOrEqual() {
        env.read { txn ->
            txn.cursor(db).use { cur ->
                // "bb" между "bravo" и "charlie" — SET_RANGE встанет на "bravo".
                val found = cur.seekRange("bb".encodeToByteArray())
                assertNotNull(found)
                assertEquals("bravo", found.key.decodeToString())
            }
        }
    }

    @Test
    fun rangeScanStopsAtBoundary() {
        // Типовой диапазонный запрос: от "bravo" до "delta" включительно.
        val keys = keysFrom(env) { cur ->
            val result = mutableListOf<String>()
            var entry = cur.seekRange("bravo".encodeToByteArray())
            while (entry != null) {
                val k = entry.key.decodeToString()
                if (k > "delta") break
                result += k
                entry = cur.next()
            }
            result
        }
        assertEquals(listOf("bravo", "charlie", "delta"), keys)
    }

    @Test
    fun emptyRangeReturnsNothing() {
        // Ключи меньше первого элемента: SET_RANGE встаёт на "alpha", и цикл
        // должен остановиться сразу по границе.
        val keys = keysFrom(env) { cur ->
            val result = mutableListOf<String>()
            var entry = cur.seekRange("aaa".encodeToByteArray())
            while (entry != null) {
                val k = entry.key.decodeToString()
                if (k > "aaa") break
                result += k
                entry = cur.next()
            }
            result
        }
        assertTrue(keys.isEmpty(), "ожидали пустой диапазон, got $keys")
    }

    @Test
    fun cursorPutAndDelete() {
        env.write { txn ->
            txn.cursor(db).use { cur ->
                assertTrue(cur.put("foxtrot".encodeToByteArray(), "v-f".encodeToByteArray()))
                assertNotNull(cur.seek("foxtrot".encodeToByteArray()))
            }
        }

        env.write { txn ->
            txn.cursor(db).use { cur ->
                assertNotNull(cur.seek("foxtrot".encodeToByteArray()))
                cur.delete()
                assertNull(cur.seek("foxtrot".encodeToByteArray()))
            }
        }
    }

    @Test
    fun emptyDatabaseIteratesNothing() {
        val empty = env.database("empty")
        env.read { txn ->
            txn.cursor(empty).use { cur ->
                assertNull(cur.first())
                assertEquals(0, cur.entries().count())
            }
        }
    }

    @Test
    fun duplicateKeysAreCounted() {
        // MDB_DUPSORT: у одного ключа несколько значений. Нужно, например, для
        // индексов ORM: колонка не уникальна, а ключ индекса — значение этой
        // колонки.
        val dups = env.database("dups", duplicateKeys = true)
        env.write { txn ->
            txn.cursor(dups).use { cur ->
                for (v in listOf("b", "a", "c")) {
                    cur.put("key".encodeToByteArray(), v.encodeToByteArray())
                }
            }
        }

        env.read { txn ->
            txn.cursor(dups).use { cur ->
                val at = cur.seek("key".encodeToByteArray())
                assertNotNull(at)
                assertEquals(3, cur.count(), "у ключа обязано быть три значения")

                // Значения дублей тоже отсортированы — по байтам.
                val values = mutableListOf<String>()
                var e = cur.get(LmdbConstants.MDB_FIRST_DUP)
                while (e != null) {
                    values += e.value.decodeToString()
                    e = cur.get(LmdbConstants.MDB_NEXT_DUP)
                }
                assertEquals(listOf("a", "b", "c"), values)
            }
        }
    }

    @Test
    fun nextNoDupSkipsDuplicates() {
        val dups = env.database("dups2", duplicateKeys = true)
        env.write { txn ->
            txn.cursor(dups).use { cur ->
                for (k in listOf("a", "b")) {
                    for (v in 1..3) {
                        cur.put(k.encodeToByteArray(), "$k$v".encodeToByteArray())
                    }
                }
            }
        }

        env.read { txn ->
            txn.cursor(dups).use { cur ->
                var entry = cur.first()
                val keys = mutableListOf<String>()
                while (entry != null) {
                    keys += entry.key.decodeToString()
                    entry = cur.next(noDuplicate = true)
                }
                assertEquals(listOf("a", "b"), keys, "NEXT_NODUP обязан пропускать дубли")
            }
        }
    }

    @Test
    fun cursorClosedAfterUse() {
        env.read { txn ->
            val cur = txn.cursor(db)
            cur.use { }
            assertTrue(!cur.isOpen)
        }
    }
}
