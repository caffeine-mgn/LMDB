package pw.binom.db.klmdb.korm


import pw.binom.db.klmdb.korm.RowCodec.toCell
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.encoding.AbstractDecoder
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.modules.EmptySerializersModule
import kotlinx.serialization.modules.SerializersModule

/**
 * Собирает объект обратно из полей строки [RowCodec].
 *
 * ## Как работает
 *
 * `kotlinx.serialization` ведёт декодирование сам: спрашивает `decodeElementIndex`
 * — какой следующий индекс заполнять, потом дёргает соответствующий `decode*`.
 * Мы отвечаем индекс по имени поля, поэтому порядок полей в строке значения
 * не имеет: строка от старой версии, где поля шли иначе, всё равно прочитается.
 *
 * ## Почему отсутствие поля — ошибка, а не значение по умолчанию
 *
 * Если в строке нет колонки, которую ждёт класс, это значит «данные записаны
 * другой версией схемы». Молча подставить `null`/ноль — соврать: объект
 * получится, а данные в нём — нет.
 *
 * Но `nullable`-поле без значения трактуется как `null` — это ровно то, что
 * значит отсутствие значения.
 */
@OptIn(ExperimentalSerializationApi::class)
internal class RowDecoder(
    private val descriptor: SerialDescriptor,
    private val cells: Map<String, RowCodec.Cell>,
) : AbstractDecoder() {

    override val serializersModule: SerializersModule = EmptySerializersModule()

    private var index = -1

    private fun nextIndex(): Int {
        index++
        while (index < descriptor.elementsCount) {
            val name = descriptor.getElementName(index)
            if (cells.containsKey(name)) return index
            index++
        }
        return CompositeDecoder.DECODE_DONE
    }

    override fun decodeElementIndex(descriptor: SerialDescriptor): Int = nextIndex()

    override fun decodeSequentially(): Boolean = false

    private fun cell(): RowCodec.Cell {
        val name = descriptor.getElementName(index)
        return cells[name] ?: error("в строке нет колонки «$name»")
    }

    override fun decodeNotNullMark(): Boolean = cell() !is RowCodec.Cell.Null

    override fun decodeNull(): Nothing? = null

    override fun decodeBoolean(): Boolean =
        (cell() as RowCodec.Cell.Bool).value

    override fun decodeByte(): Byte = (cell() as RowCodec.Cell.Int8).value

    override fun decodeShort(): Short = when (val c = cell()) {
        is RowCodec.Cell.Int16 -> c.value
        is RowCodec.Cell.Int8 -> c.value.toShort()
        else -> typeError("Short", c)
    }

    override fun decodeInt(): Int = when (val c = cell()) {
        is RowCodec.Cell.Int32 -> c.value
        is RowCodec.Cell.Int16 -> c.value.toInt()
        is RowCodec.Cell.Int8 -> c.value.toInt()
        else -> typeError("Int", c)
    }

    override fun decodeLong(): Long = when (val c = cell()) {
        is RowCodec.Cell.Int64 -> c.value
        is RowCodec.Cell.Int32 -> c.value.toLong()
        is RowCodec.Cell.Int16 -> c.value.toLong()
        is RowCodec.Cell.Int8 -> c.value.toLong()
        else -> typeError("Long", c)
    }

    override fun decodeFloat(): Float = when (val c = cell()) {
        is RowCodec.Cell.Float32 -> c.value
        is RowCodec.Cell.Float64 -> c.value.toFloat()
        else -> typeError("Float", c)
    }

    override fun decodeDouble(): Double = when (val c = cell()) {
        is RowCodec.Cell.Float64 -> c.value
        is RowCodec.Cell.Float32 -> c.value.toDouble()
        else -> typeError("Double", c)
    }

    override fun decodeString(): String = when (val c = cell()) {
        is RowCodec.Cell.Text -> c.value
        else -> typeError("String", c)
    }

    override fun decodeChar(): Char = decodeString().single()

    override fun decodeEnum(enumDescriptor: SerialDescriptor): Int {
        val name = decodeString()
        for (i in 0 until enumDescriptor.elementsCount) {
            if (enumDescriptor.getElementName(i) == name) return i
        }
        throw IllegalStateException(
            "в строке значение «$name», которого нет в enum ${enumDescriptor.serialName}. " +
                "Данные записаны другой версией схемы.",
        )
    }

    override fun decodeInline(
        descriptor: SerialDescriptor,
    ): kotlinx.serialization.encoding.Decoder = this

    private fun typeError(expected: String, actual: RowCodec.Cell): Nothing =
        throw IllegalStateException(
            "колонка «${descriptor.getElementName(index)}»: ожидали $expected, " +
                "в строке ${actual::class.simpleName}",
        )
}

/**
 * Чтение и запись сущностей через кодек.
 *
 * Публичный фасад над internal-декодером: `AbstractDecoder` наружу не нужен.
 */
@OptIn(ExperimentalSerializationApi::class)
object EntityDecoder {

    /** Собрать объект из строки. */
    fun <T> decode(serializer: KSerializer<T>, row: ByteArray): T {
        val cells = RowCodec.decode(row).associate { it.name to it.toCell() }
        val decoder = RowDecoder(serializer.descriptor, cells)
        return decoder.decodeSerializableValue(serializer)
    }

    /**
     * Проверить, что сущность вообще годится для LMDB-таблицы.
     *
     * Бросает с объяснением, если в классе есть вложенность или коллекция:
     * плоская таблица их не вместит, и лучше узнать это при первом сохранении,
     * чем получить молча потерянные поля.
     */
    fun validate(descriptor: SerialDescriptor) {
        for (i in 0 until descriptor.elementsCount) {
            val name = descriptor.getElementName(i)
            var d = descriptor.getElementDescriptor(i)
            if (d.isNullable && d.kind != SerialKind.CONTEXTUAL) {
                d = d.getElementDescriptor(0)
            }
            when (d.kind) {
                is PrimitiveKind, SerialKind.ENUM -> Unit
                SerialKind.CONTEXTUAL -> Unit
                else -> throw UnsupportedOperationException(
                    "поле «$name» (${d.serialName}) не скаляр: LMDB-таблица плоская. " +
                        "Вложенные объекты и коллекции требуют отдельной таблицы.",
                )
            }
        }
    }
}
