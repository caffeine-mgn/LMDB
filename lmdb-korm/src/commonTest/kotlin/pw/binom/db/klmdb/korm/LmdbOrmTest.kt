package pw.binom.db.klmdb.korm

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import pw.binom.db.klmdb.LmdbConfig
import pw.binom.db.klmdb.LmdbEnv
import pw.binom.db.orm.ColumnName
import pw.binom.db.orm.Id
import pw.binom.db.orm.Index
import pw.binom.db.orm.TableName
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Serializable
@TableName("users")
data class User(
    @Id
    @ColumnName("user_id")
    val id: String,
    @ColumnName("full_name")
    val name: String,
    val city: String,
    val age: Int,
    val active: Boolean = true,
    val score: Double? = null,
)

@Serializable
@TableName("events")
data class Event(
    @Id
    val id: Long,
    val title: String,
    val severity: Severity,
)

@Serializable
enum class Severity { LOW, MEDIUM, HIGH }

@Serializable
@TableName("indexed")
@Index(name = "city_idx", columns = ["city"])
data class IndexedRow(
    @Id
    val id: Int,
    val city: String,
    val payload: String,
)

@Serializable
@TableName("nested_bad")
data class NestedBad(
    @Id
    val id: String,
    val inner: User,
)

/**
 * ORM-слой: CRUD, индексы, типы.
 *
 * Проверяется то, что реально может сломаться: первичный ключ как ключ LMDB,
 * сортировка по нему, согласованность индексов при обновлении и поведение на
 * типах, которых в плоской таблице быть не должно.
 */
class LmdbOrmTest {

    private lateinit var dir: String
    private lateinit var env: LmdbEnv
    private lateinit var orm: LmdbOrm

    @BeforeTest
    fun setUp() {
        dir = ormTestTempDir("klmdb-orm")
        env = LmdbEnv.open(LmdbConfig(path = dir, mapSize = 16L * 1024 * 1024))
        orm = LmdbOrm.of(env)
        orm.createSchema(User.serializer(), Event.serializer(), IndexedRow.serializer())
    }

    @AfterTest
    fun tearDown() {
        env.close()
        ormTestDeleteDir(dir)
    }

    @Test
    fun insertAndFindById() {
        val user = User(id = "u1", name = "Порфирий", city = "Магнитогорск", age = 60)
        assertTrue(orm.insert(User.serializer(), user))

        val found = orm.findById(User.serializer(), "u1")
        assertNotNull(found)
        assertEquals(user, found)
    }

    @Test
    fun insertWithNoOverwriteReportsConflict() {
        val user = User(id = "u1", name = "Порфирий", city = "Магнитогорск", age = 60)
        assertTrue(orm.insert(User.serializer(), user))
        assertFalse(
            orm.insert(User.serializer(), user.copy(name = "Другой"), noOverwrite = true),
            "вторая вставка с тем же ключом должна вернуть false",
        )
        assertEquals("Порфирий", orm.findById(User.serializer(), "u1")?.name)
    }

    @Test
    fun updateReplacesRow() {
        orm.insert(User.serializer(), User("u1", "Порфирий", "Магнитогорск", 60))
        orm.update(User.serializer(), User("u1", "Порфирий Петрович", "Челябинск", 61))

        val found = orm.findById(User.serializer(), "u1")
        assertNotNull(found)
        assertEquals("Порфирий Петрович", found.name)
        assertEquals("Челябинск", found.city)
        assertEquals(61, found.age)
    }

    @Test
    fun upsertReportsWhetherInserted() {
        val user = User("u1", "Порфирий", "Магнитогорск", 60)
        assertTrue(orm.upsert(User.serializer(), user), "первый upsert — вставка")
        assertFalse(
            orm.upsert(User.serializer(), user.copy(age = 61)),
            "второй upsert — обновление",
        )
        assertEquals(61, orm.findById(User.serializer(), "u1")?.age)
    }

    @Test
    fun deleteById() {
        orm.insert(User.serializer(), User("u1", "Порфирий", "Магнитогорск", 60))
        assertTrue(orm.deleteById(User.serializer(), "u1"))
        assertNull(orm.findById(User.serializer(), "u1"))
        assertFalse(orm.deleteById(User.serializer(), "u1"), "повторное удаление — false")
    }

    @Test
    fun findAllReturnsSortedByPrimaryKey() {
        for (id in listOf("c", "a", "b")) {
            orm.insert(User.serializer(), User(id, "name-$id", "city", 20))
        }
        val ids = orm.findAll(User.serializer()).map { it.id }
        assertEquals(listOf("a", "b", "c"), ids)
    }

    @Test
    fun numericKeySortsNumericallyNotLexicographically() {
        // Главная проверка big-endian кодирования: как текст "10" < "9", а как
        // числа 9 < 10. Если ключ кодировать неправильно, порядок будет
        // лексикографическим — и диапазонные запросы врут.
        for (id in listOf(10L, 9L, 100L, 1L)) {
            orm.insert(Event.serializer(), Event(id, "event-$id", Severity.LOW))
        }
        val ids = orm.findAll(Event.serializer()).map { it.id }
        assertEquals(listOf(1L, 9L, 10L, 100L), ids, "числовой порядок, не строковый")
    }

    @Test
    fun enumIsStoredAsName() {
        orm.insert(Event.serializer(), Event(1, "critical", Severity.HIGH))
        val found = orm.findById(Event.serializer(), 1L)
        assertEquals(Severity.HIGH, found?.severity)
    }

    @Test
    fun nullableFieldRoundTrip() {
        orm.insert(User.serializer(), User("u1", "A", "B", 1, score = null))
        orm.insert(User.serializer(), User("u2", "C", "D", 2, score = 3.5))

        assertNull(orm.findById(User.serializer(), "u1")?.score)
        assertEquals(3.5, orm.findById(User.serializer(), "u2")?.score)
    }

    @Test
    fun booleanRoundTrip() {
        orm.insert(User.serializer(), User("u1", "A", "B", 1, active = false))
        assertEquals(false, orm.findById(User.serializer(), "u1")?.active)
    }

    @Test
    fun unicodeStringsSurvive() {
        val user = User("u1", "Порфирий Петрович 🕵", "Магнитогорск", 60)
        orm.insert(User.serializer(), user)
        assertEquals(user, orm.findById(User.serializer(), "u1"))
    }

    @Test
    fun emptyStringFieldIsPreserved() {
        orm.insert(User.serializer(), User("u1", "", "", 0))
        val found = orm.findById(User.serializer(), "u1")
        assertEquals("", found?.name)
        assertEquals("", found?.city)
    }

    // ------------------------------------------------------------ индексы

    @Test
    fun findByIndexReturnsMatches() {
        orm.insert(IndexedRow.serializer(), IndexedRow(1, "Магнитогорск", "a"))
        orm.insert(IndexedRow.serializer(), IndexedRow(2, "Магнитогорск", "b"))
        orm.insert(IndexedRow.serializer(), IndexedRow(3, "Челябинск", "c"))

        val found = orm.findByIndex(IndexedRow.serializer(), "city_idx", "Магнитогорск")
        assertEquals(2, found.size)
        assertEquals(setOf("a", "b"), found.map { it.payload }.toSet())
    }

    @Test
    fun indexStaysConsistentAfterUpdate() {
        // Самая коварная ошибка ORM: строка обновилась, а индекс остался на
        // старом значении. Данные в строках верны, поиск — врёт.
        orm.insert(IndexedRow.serializer(), IndexedRow(1, "Омск", "x"))
        assertEquals(1, orm.findByIndex(IndexedRow.serializer(), "city_idx", "Омск").size)

        orm.update(IndexedRow.serializer(), IndexedRow(1, "Томск", "x"))

        assertEquals(
            0,
            orm.findByIndex(IndexedRow.serializer(), "city_idx", "Омск").size,
            "старое значение не должно остаться в индексе",
        )
        assertEquals(1, orm.findByIndex(IndexedRow.serializer(), "city_idx", "Томск").size)
    }

    @Test
    fun indexClearedOnDelete() {
        orm.insert(IndexedRow.serializer(), IndexedRow(1, "Омск", "x"))
        orm.deleteById(IndexedRow.serializer(), 1)
        assertEquals(0, orm.findByIndex(IndexedRow.serializer(), "city_idx", "Омск").size)
    }

    // ------------------------------------------------------- отказы и границы

    @Test
    fun entityWithoutIdIsRejected() {
        val failure = assertFailsWith<IllegalStateException> {
            orm.insert(NoId.serializer(), NoId("x"))
        }
        assertTrue(
            failure.message?.contains("@Id") == true,
            "сообщение должно указывать на @Id: ${failure.message}",
        )
    }

    @Test
    fun nestedEntityIsRejected() {
        val failure = assertFailsWith<UnsupportedOperationException> {
            orm.insert(NestedBad.serializer(), NestedBad("id", User("u", "n", "c", 1)))
        }
        assertTrue(
            failure.message?.contains("плоская") == true,
            "сообщение должно объяснять причину: ${failure.message}",
        )
    }

    @Test
    fun transactionCommitsAtomically() {
        orm.transaction { tx, txn ->
            tx.insert(txn, User.serializer(), User("u1", "A", "B", 1))
            tx.insert(txn, User.serializer(), User("u2", "C", "D", 2))
        }
        assertEquals(2, orm.findAll(User.serializer()).size)
    }

    @Test
    fun transactionRollsBackOnException() {
        assertFailsWith<IllegalStateException> {
            orm.transaction { tx, txn ->
                tx.insert(txn, User.serializer(), User("u1", "A", "B", 1))
                error("бизнес-ошибка")
            }
        }
        assertEquals(0, orm.findAll(User.serializer()).size, "транзакция обязана откатиться")
    }

    @Test
    fun countMatchesRows() {
        for (i in 1..5) orm.insert(User.serializer(), User("u$i", "n", "c", i))
        assertEquals(5, orm.count(User.serializer()))
    }

    @Test
    fun deleteAllClearsTable() {
        for (i in 1..3) orm.insert(User.serializer(), User("u$i", "n", "c", i))
        orm.deleteAll(User.serializer())
        assertEquals(0, orm.count(User.serializer()))
    }
}

@Serializable
@TableName("no_id")
data class NoId(
    @SerialName("id")
    val id: String,
)
