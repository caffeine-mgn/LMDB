package pw.binom.db.klmdb.kdatabase

import kotlinx.coroutines.test.runTest
import pw.binom.db.DatabaseEngine
import pw.binom.db.LockStrategy
import pw.binom.db.klmdb.LmdbConfig
import pw.binom.db.klmdb.LmdbEnv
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
 * Хранилище строк и индексы поверх LMDB.
 *
 * Проверяем то, ради чего модуль существует: строка по ключу, диапазонный
 * обход, индекс с составным ключом. Плюс — что фасад `Connection` честно
 * отказывает на SQL, а не притворяется.
 */
class LmdbTableStoreTest {

    private lateinit var dir: String
    private lateinit var env: LmdbEnv
    private lateinit var registry: DbRegistry
    private lateinit var store: LmdbTableStore

    @BeforeTest
    fun setUp() {
        dir = testTempDir("klmdb-store")
        env = LmdbEnv.open(LmdbConfig(path = dir, mapSize = 8L * 1024 * 1024))
        registry = DbRegistry(env)
        store = LmdbTableStore(env, registry, "users")
    }

    @AfterTest
    fun tearDown() {
        env.close()
        testDeleteDir(dir)
    }

    @Test
    fun putAndGetRow() {
        val pk = "u1".encodeToByteArray()
        val row = "Порфирий Петрович".encodeToByteArray()

        env.write { txn -> store.put(txn, pk, row) }

        val read = env.read { txn -> store.get(txn, pk) }
        assertNotNull(read)
        assertContentEquals(row, read)
    }

    @Test
    fun missingRowIsNull() {
        assertNull(env.read { txn -> store.get(txn, "нет".encodeToByteArray()) })
    }

    @Test
    fun deleteRow() {
        val pk = "u1".encodeToByteArray()
        env.write { txn -> store.put(txn, pk, "row".encodeToByteArray()) }

        assertTrue(env.write { txn -> store.delete(txn, pk) })
        assertNull(env.read { txn -> store.get(txn, pk) })
        assertFalse(env.write { txn -> store.delete(txn, pk) })
    }

    @Test
    fun allReturnsSortedKeys() {
        env.write { txn ->
            for (k in listOf("c", "a", "b")) {
                store.put(txn, k.encodeToByteArray(), "row-$k".encodeToByteArray())
            }
        }

        val keys = env.read { txn -> store.all(txn).map { it.first.decodeToString() } }
        assertEquals(listOf("a", "b", "c"), keys)
    }

    @Test
    fun countReportsRows() {
        env.write { txn ->
            for (i in 1..7) {
                store.put(txn, "k$i".encodeToByteArray(), "v$i".encodeToByteArray())
            }
        }
        assertEquals(7, store.count())
    }

    @Test
    fun scanRespectsBounds() {
        env.write { txn ->
            for (k in listOf("a", "b", "c", "d", "e")) {
                store.put(txn, k.encodeToByteArray(), "row-$k".encodeToByteArray())
            }
        }

        val picked = env.read { txn ->
            val acc = mutableListOf<String>()
            store.scan(txn, from = "b".encodeToByteArray(), to = "d".encodeToByteArray()) { k, _ ->
                acc += k.decodeToString()
            }
            acc
        }
        assertEquals(listOf("b", "c", "d"), picked, "границы включительно")
    }

    @Test
    fun scanWithOpenBounds() {
        env.write { txn ->
            for (k in listOf("a", "b", "c")) {
                store.put(txn, k.encodeToByteArray(), "row-$k".encodeToByteArray())
            }
        }

        val fromC = env.read { txn ->
            val acc = mutableListOf<String>()
            store.scan(txn, from = "c".encodeToByteArray()) { k, _ -> acc += k.decodeToString() }
            acc
        }
        assertEquals(listOf("c"), fromC)

        val toB = env.read { txn ->
            val acc = mutableListOf<String>()
            store.scan(txn, to = "b".encodeToByteArray()) { k, _ -> acc += k.decodeToString() }
            acc
        }
        assertEquals(listOf("a", "b"), toB)
    }

    // ------------------------------------------------------------- индексы

    @Test
    fun indexLookupFindsRows() {
        env.write { txn ->
            // Три пользователя, двое из Магнитогорска.
            store.put(txn, "u1".encodeToByteArray(), "first".encodeToByteArray())
            store.indexPut(txn, "city", "Магнитогорск".encodeToByteArray(), "u1".encodeToByteArray())

            store.put(txn, "u2".encodeToByteArray(), "second".encodeToByteArray())
            store.indexPut(txn, "city", "Магнитогорск".encodeToByteArray(), "u2".encodeToByteArray())

            store.put(txn, "u3".encodeToByteArray(), "third".encodeToByteArray())
            store.indexPut(txn, "city", "Челябинск".encodeToByteArray(), "u3".encodeToByteArray())
        }

        val pks = env.read { txn ->
            store.indexLookup(txn, "city", "Магнитогорск".encodeToByteArray())
        }
        assertEquals(2, pks.size, "двое из Магнитогорска")
        assertTrue(pks.map { it.decodeToString() }.containsAll(listOf("u1", "u2")))

        val rows = env.read { txn ->
            store.findByIndex(txn, "city", "Магнитогорск".encodeToByteArray())
        }
        assertEquals(setOf("first", "second"), rows.map { it.decodeToString() }.toSet())
    }

    @Test
    fun indexDeleteRemovesEntry() {
        env.write { txn ->
            store.put(txn, "u1".encodeToByteArray(), "row".encodeToByteArray())
            store.indexPut(txn, "city", "Омск".encodeToByteArray(), "u1".encodeToByteArray())
        }
        assertEquals(
            1,
            env.read { txn -> store.indexLookup(txn, "city", "Омск".encodeToByteArray()).size },
        )

        env.write { txn ->
            store.indexDelete(txn, "city", "Омск".encodeToByteArray(), "u1".encodeToByteArray())
        }
        assertEquals(
            0,
            env.read { txn -> store.indexLookup(txn, "city", "Омск".encodeToByteArray()).size },
        )
    }

    @Test
    fun indexWithBinaryZeroInsideValue() {
        // Ключевое свойство кодирования: значение с 0x00 внутри не должно
        // ломать границу диапазона. Если бы разделителем был 0x00, этот тест
        // упал бы — и в реальной жизни тоже (бинарные колонки, хэши).
        val tricky = byteArrayOf(0x41, 0x00, 0x42)

        env.write { txn ->
            store.put(txn, "pk1".encodeToByteArray(), "r1".encodeToByteArray())
            store.indexPut(txn, "bin", tricky, "pk1".encodeToByteArray())

            store.put(txn, "pk2".encodeToByteArray(), "r2".encodeToByteArray())
            store.indexPut(txn, "bin", byteArrayOf(0x41, 0x00, 0x43), "pk2".encodeToByteArray())
        }

        val pks = env.read { txn -> store.indexLookup(txn, "bin", tricky) }
        assertEquals(1, pks.size, "должна найтись ровно одна строка с этим значением")
        assertEquals("pk1", pks.single().decodeToString())
    }

    @Test
    fun indexKeyRoundTrip() {
        val value = "значение".encodeToByteArray()
        val pk = byteArrayOf(1, 2, 3, 0, 5)
        val key = Schema.indexKey(value, pk)
        assertContentEquals(pk, Schema.primaryKeyFromIndexKey(key))
    }

    @Test
    fun indexPrefixIsPrefixOfIndexKey() {
        val value = "abc".encodeToByteArray()
        val key = Schema.indexKey(value, "pk".encodeToByteArray())
        assertTrue(key.startsWith(Schema.indexPrefix(value)))
    }

    // ------------------------------------------------------------------ фасад

    @Test
    fun prepareSqlFailsWithExplanation() = runTest {
        val conn = LmdbConnection(env, registry)
        val failure = assertFailsWith<UnsupportedOperationException> {
            conn.prepare("SELECT * FROM users")
        }
        val message = failure.message ?: ""
        assertTrue(
            message.contains("ключ-значение"),
            "сообщение должно объяснять причину, а не просто падать: $message",
        )
        assertTrue(
            message.contains("LmdbTableStore"),
            "сообщение должно подсказывать, что использовать вместо SQL: $message",
        )
        conn.close()
    }

    @Test
    fun connectionInfoDescribesTransactionLock() = runTest {
        val conn = LmdbConnection(env, registry)
        assertEquals(DatabaseEngine.SQLITE, conn.dbInfo.engine)
        assertEquals(
            LockStrategy.TRANSACTION_LOCK,
            conn.dbInfo.lockStrategy,
            "LMDB блокирует запись транзакцией, а не строкой",
        )
        assertEquals("", conn.dbInfo.dialect.forUpdateClause(), "FOR UPDATE в LMDB не существует")
        conn.close()
    }

    @Test
    fun connectionTransactionModeIsSerializableOnly() = runTest {
        val conn = LmdbConnection(env, registry)
        conn.setTransactionMode(pw.binom.db.TransactionMode.SERIALIZABLE)
        assertFailsWith<UnsupportedOperationException> {
            conn.setTransactionMode(pw.binom.db.TransactionMode.READ_UNCOMMITTED)
        }
        conn.close()
    }

    @Test
    fun connectionCloseRollsBackOpenTransaction() = runTest {
        val conn = LmdbConnection(env, registry)
        conn.beginTransaction()
        val txn = conn.activeTxn()
        assertNotNull(txn)
        conn.close()

        // После закрытия соединения незакоммиченная транзакция откачена:
        // файл БД должен остаться читаемым, а данных в таблице — не быть.
        val probe = LmdbTableStore(env, registry, "users")
        assertEquals(0, probe.count())
    }
}
