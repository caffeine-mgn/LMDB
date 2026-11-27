package pw.binom.db.klmdb.korm

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind

/**
 * Бинарный формат строки таблицы.
 *
 * ## Почему не JSON и не `kotlinx.serialization` целиком
 *
 * LMDB хранит байты, и значение — это вся строка. Вариантов два: писать
 * строку как JSON (просто, но раздуто и медленно) или бинарным форматом
 * фиксированной раскладки. Второй быстрее, но требует, чтобы формат был
 * стабилен между версиями: изменение порядка колонок сделало бы старые строки
 * нечитаемыми.
 *
 * Поэтому формат **самоописывающийся по колонкам**: в начале каждой строки
 * записано число колонок и их имена. Это стоит десятки байт, зато строка,
 * записанная версией 0.1.0, читается версией 0.9.0, даже если между ними
 * поменялись поля. Для встраиваемой БД, которую кладут в приложение и
 * обновляют через сторы, это важнее нескольких сэкономленных байт.
 *
 * ## Раскладка
 *
 * ```
 * [uint16be ncols] ✕ ncols { [uint16be len][utf8 name][byte type][value] }
 * ```
 *
 * `type` — тег из [ValueTag]; `value` — байты по тегу. `Null` не имеет
 * значения.
 *
 * ## Почему be, а не le
 *
 * Ключи LMDB сортируются побайтово, и порядок между платформами должен
 * совпадать. У big-endian представление целых согласовано с побайтовым
 * сравнением, что позволяет потом класть числа в ключ и получать числовой
 * порядок без отдельного `MDB_INTEGERKEY`.
 */
object RowCodec {

    /** Теги типов значений. Значения фиксированы: менять нельзя, это формат на диске. */
    internal object ValueTag {
        const val NULL: Byte = 0
        const val FALSE: Byte = 1
        const val TRUE: Byte = 2
        const val BYTE: Byte = 3
        const val SHORT: Byte = 4
        const val INT: Byte = 5
        const val LONG: Byte = 6
        const val FLOAT: Byte = 7
        const val DOUBLE: Byte = 8
        const val STRING: Byte = 9
        const val BYTES: Byte = 10
    }

    /** Одно поле строки: имя колонки и сырые байты значения с тегом. */
    class Field(val name: String, val tag: Byte, val bytes: ByteArray)

    /**
     * Значение ячейки в терминах Kotlin.
     *
     * Отдельный sealed-класс, а не `Any?`: закрытый набор гарантирует, что
     * кодек умеет закодировать всё, что может в него прийти, и ошибка —
     * у вызывающего на этапе компиляции, а не у нас в рантайме.
     */
    sealed interface Cell {
        data object Null : Cell
        data class Bool(val value: Boolean) : Cell
        data class Int8(val value: Byte) : Cell
        data class Int16(val value: Short) : Cell
        data class Int32(val value: Int) : Cell
        data class Int64(val value: Long) : Cell
        data class Float32(val value: Float) : Cell
        data class Float64(val value: Double) : Cell
        data class Text(val value: String) : Cell
        data class Bytes(val value: ByteArray) : Cell {
            override fun equals(other: Any?): Boolean =
                other is Bytes && value.contentEquals(other.value)

            override fun hashCode(): Int = value.contentHashCode()
        }
    }

    // ------------------------------------------------------------------ запись

    /** Собрать строку из набора колонок. */
    fun encode(columns: List<Pair<String, Cell>>): ByteArray {
        val buf = ByteWriter()
        buf.writeU16(columns.size)
        for ((name, cell) in columns) {
            val nameBytes = name.encodeToByteArray()
            buf.writeU16(nameBytes.size)
            buf.writeBytes(nameBytes)
            writeCell(buf, cell)
        }
        return buf.toByteArray()
    }

    private fun writeCell(buf: ByteWriter, cell: Cell) {
        when (cell) {
            Cell.Null -> buf.writeByte(ValueTag.NULL)
            is Cell.Bool -> {
                buf.writeByte(if (cell.value) ValueTag.TRUE else ValueTag.FALSE)
            }

            is Cell.Int8 -> {
                buf.writeByte(ValueTag.BYTE)
                buf.writeByte(cell.value)
            }

            is Cell.Int16 -> {
                buf.writeByte(ValueTag.SHORT)
                buf.writeU16(cell.value.toInt() and 0xFFFF)
            }

            is Cell.Int32 -> {
                buf.writeByte(ValueTag.INT)
                buf.writeU32(cell.value.toLong() and 0xFFFFFFFFL)
            }

            is Cell.Int64 -> {
                buf.writeByte(ValueTag.LONG)
                buf.writeU64(cell.value)
            }

            is Cell.Float32 -> {
                buf.writeByte(ValueTag.FLOAT)
                buf.writeU32(cell.value.toRawBits().toLong() and 0xFFFFFFFFL)
            }

            is Cell.Float64 -> {
                buf.writeByte(ValueTag.DOUBLE)
                buf.writeU64(cell.value.toRawBits())
            }

            is Cell.Text -> {
                val bytes = cell.value.encodeToByteArray()
                buf.writeByte(ValueTag.STRING)
                buf.writeU32(bytes.size.toLong())
                buf.writeBytes(bytes)
            }

            is Cell.Bytes -> {
                buf.writeByte(ValueTag.BYTES)
                buf.writeU32(cell.value.size.toLong())
                buf.writeBytes(cell.value)
            }
        }
    }

    // ------------------------------------------------------------------ чтение

    /** Разобрать строку в поля. */
    fun decode(row: ByteArray): List<Field> {
        val r = ByteReader(row)
        val n = r.readU16()
        val out = ArrayList<Field>(n)
        repeat(n) {
            val nameLen = r.readU16()
            val name = r.readBytes(nameLen).decodeToString()
            val tag = r.readByte()
            val bytes = when (tag) {
                ValueTag.NULL -> ByteArray(0)
                ValueTag.FALSE, ValueTag.TRUE -> ByteArray(0)
                ValueTag.BYTE -> r.readBytes(1)
                ValueTag.SHORT -> r.readBytes(2)
                ValueTag.INT -> r.readBytes(4)
                ValueTag.LONG -> r.readBytes(8)
                ValueTag.FLOAT -> r.readBytes(4)
                ValueTag.DOUBLE -> r.readBytes(8)
                ValueTag.STRING, ValueTag.BYTES -> {
                    val len = r.readU32().toInt()
                    r.readBytes(len)
                }

                else -> throw IllegalStateException(
                    "неизвестный тег $tag в строке таблицы: формат повреждён или " +
                        "записан несовместимой версией klmdb",
                )
            }
            out += Field(name, tag, bytes)
        }
        return out
    }

    /** Перевести поле в [Cell] для ORM-чтения. */
    fun Field.toCell(): Cell = when (tag) {
        ValueTag.NULL -> Cell.Null
        ValueTag.FALSE -> Cell.Bool(false)
        ValueTag.TRUE -> Cell.Bool(true)
        ValueTag.BYTE -> Cell.Int8(bytes[0])
        ValueTag.SHORT -> Cell.Int16(readI16(bytes))
        ValueTag.INT -> Cell.Int32(readI32(bytes))
        ValueTag.LONG -> Cell.Int64(readI64(bytes))
        ValueTag.FLOAT -> Cell.Float32(Float.fromBits(readI32(bytes)))
        ValueTag.DOUBLE -> Cell.Float64(Double.fromBits(readI64(bytes)))
        ValueTag.STRING -> Cell.Text(bytes.decodeToString())
        ValueTag.BYTES -> Cell.Bytes(bytes)
        else -> throw IllegalStateException("неизвестный тег $tag")
    }

    // ------------------------------------------------------------- помощники

    private fun readI16(b: ByteArray): Short =
        (((b[0].toInt() and 0xFF) shl 8) or (b[1].toInt() and 0xFF)).toShort()

    private fun readI32(b: ByteArray): Int =
        ((b[0].toInt() and 0xFF) shl 24) or
            ((b[1].toInt() and 0xFF) shl 16) or
            ((b[2].toInt() and 0xFF) shl 8) or
            (b[3].toInt() and 0xFF)

    private fun readI64(b: ByteArray): Long {
        var v = 0L
        for (i in 0 until 8) {
            v = (v shl 8) or (b[i].toLong() and 0xFF)
        }
        return v
    }

    /**
     * Кодирование по [SerialDescriptor] и объекту произвольного типа.
     *
     * Отдельный мини-энкодер, а не `ValueEncoder` из `korm`: тот `internal` и
     * завязан на `SqlValue`. Здесь — плоская раскладка по именам колонок,
     * которая сразу ложится в [RowCodec].
     */
    @OptIn(ExperimentalSerializationApi::class)
    internal fun kindOf(d: SerialDescriptor): PrimitiveKind? =
        if (d.kind == SerialKind.ENUM || d.kind == StructureKind.CLASS) null else d.kind as? PrimitiveKind
}

/**
 * Писатель байтов с big-endian порядком.
 *
 * Свой, а не `kotlinx-io`/`ByteArrayOutputStream`: нужны ровно четыре операции,
 * а лишняя зависимость в библиотеке про KV-хранилище — это лишняя зависимость
 * у потребителя.
 */
internal class ByteWriter(initial: Int = 64) {
    private var buf = ByteArray(initial)
    private var size = 0

    private fun ensure(extra: Int) {
        if (size + extra <= buf.size) return
        var cap = buf.size * 2
        while (cap < size + extra) cap *= 2
        buf = buf.copyOf(cap)
    }

    fun writeByte(b: Byte) {
        ensure(1)
        buf[size++] = b
    }

    fun writeBytes(b: ByteArray) {
        ensure(b.size)
        b.copyInto(buf, size)
        size += b.size
    }

    fun writeU16(v: Int) {
        ensure(2)
        buf[size++] = ((v ushr 8) and 0xFF).toByte()
        buf[size++] = (v and 0xFF).toByte()
    }

    fun writeU32(v: Long) {
        ensure(4)
        for (i in 3 downTo 0) {
            buf[size++] = ((v ushr (i * 8)) and 0xFF).toByte()
        }
    }

    fun writeU64(v: Long) {
        ensure(8)
        for (i in 7 downTo 0) {
            buf[size++] = ((v ushr (i * 8)) and 0xFF).toByte()
        }
    }

    fun toByteArray(): ByteArray = buf.copyOf(size)
}

/** Читатель байтов. Симметричен [ByteWriter]. */
internal class ByteReader(private val buf: ByteArray) {
    private var pos = 0

    fun readByte(): Byte = buf[pos++]

    fun readBytes(n: Int): ByteArray {
        val out = buf.copyOfRange(pos, pos + n)
        pos += n
        return out
    }

    fun readU16(): Int {
        val v = ((buf[pos].toInt() and 0xFF) shl 8) or (buf[pos + 1].toInt() and 0xFF)
        pos += 2
        return v
    }

    fun readU32(): Long {
        var v = 0L
        for (i in 0 until 4) {
            v = (v shl 8) or (buf[pos + i].toLong() and 0xFF)
        }
        pos += 4
        return v
    }
}
