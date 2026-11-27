package pw.binom.db.klmdb.korm

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.encoding.AbstractEncoder
import kotlinx.serialization.modules.EmptySerializersModule
import kotlinx.serialization.modules.SerializersModule

/**
 * Превращает объект в строку байтов через [RowCodec], используя только
 * `SerialDescriptor`.
 *
 * ## Почему через энкодер сериализации, а не рефлексию
 *
 * Рефлексии в Kotlin/Native нет. `kotlinx.serialization` даёт
 * `AbstractEncoder`, в который плагин уже умеет писать поля объекта. Наша
 * задача — поймать эти вызовы и сложить значения в [RowCodec].
 *
 * ## Почему имена, а не индексы
 *
 * По индексам было бы компактнее, но тогда любое изменение порядка полей в
 * классе ломало бы чтение старых строк. С именами строка сама говорит, что в
 * ней лежит, и старые данные переживают переупорядочивание полей.
 *
 * ## Что не поддержано
 *
 * Вложенные объекты (`@Embedded`) и коллекции. Первое — потому что плоская
 * таблица не имеет вложенности; второе — потому что список в колонке требует
 * отдельного формата, и придумывать его молча не стоит. Оба случая дают
 * внятную ошибку, а не тихую потерю данных.
 */
internal class RowEncoder : AbstractEncoder() {

    private val fields = mutableListOf<Pair<String, RowCodec.Cell>>()

    override val serializersModule: SerializersModule = EmptySerializersModule()

    /** Текущее имя поля — выставляется в [encodeElement]. */
    private var pendingName: String? = null

    private fun put(cell: RowCodec.Cell) {
        val name = pendingName
            ?: error("значение вне поля: сериализатор вызвал encode* без encodeElement")
        fields += name to cell
    }

    override fun encodeElement(descriptor: SerialDescriptor, index: Int): Boolean {
        pendingName = descriptor.getElementName(index)
        return true
    }

    override fun encodeNull() = put(RowCodec.Cell.Null)
    override fun encodeBoolean(value: Boolean) = put(RowCodec.Cell.Bool(value))
    override fun encodeByte(value: Byte) = put(RowCodec.Cell.Int8(value))
    override fun encodeShort(value: Short) = put(RowCodec.Cell.Int16(value))
    override fun encodeInt(value: Int) = put(RowCodec.Cell.Int32(value))
    override fun encodeLong(value: Long) = put(RowCodec.Cell.Int64(value))
    override fun encodeFloat(value: Float) = put(RowCodec.Cell.Float32(value))
    override fun encodeDouble(value: Double) = put(RowCodec.Cell.Float64(value))
    override fun encodeString(value: String) = put(RowCodec.Cell.Text(value))
    override fun encodeChar(value: Char) = put(RowCodec.Cell.Text(value.toString()))

    override fun encodeEnum(enumDescriptor: SerialDescriptor, index: Int) {
        // Enum хранится как имя константы: перестановка констант в исходнике
        // не должна менять смысл уже записанных данных.
        put(RowCodec.Cell.Text(enumDescriptor.getElementName(index)))
    }

    override fun encodeInline(descriptor: SerialDescriptor): kotlinx.serialization.encoding.Encoder {
        // Inline-классы (в том числе `@JvmInline value class`) прозрачны:
        // их значение лежит в единственном поле.
        return this
    }

    override fun beginStructure(descriptor: SerialDescriptor): kotlinx.serialization.encoding.CompositeEncoder {
        if (descriptor.kind == StructureKind.CLASS && fields.isNotEmpty()) {
            throw UnsupportedOperationException(
                "вложенный объект «${descriptor.serialName}» в LMDB-таблице не поддержан: " +
                    "таблица плоская. Вынесите поля в корень сущности.",
            )
        }
        return this
    }

    override fun beginCollection(
        descriptor: SerialDescriptor,
        collectionSize: Int,
    ): kotlinx.serialization.encoding.CompositeEncoder {
        throw UnsupportedOperationException(
            "коллекция «${descriptor.serialName}» в LMDB-таблице не поддержана: " +
                "для списков нужна отдельная таблица или формат, а не тихая сериализация в колонку.",
        )
    }

    fun result(): ByteArray = RowCodec.encode(fields)
}

/**
 * Кодирование сущности в строку.
 *
 * Публичная обёртка над internal-энкодером: `AbstractEncoder` в API наружу
 * выставлять незачем.
 */
@OptIn(ExperimentalSerializationApi::class)
object EntityCodec {

    /** Сериализовать объект в строку таблицы. */
    fun <T> encode(serializer: KSerializer<T>, value: T): ByteArray {
        val encoder = RowEncoder()
        encoder.encodeSerializableValue(serializer, value)
        return encoder.result()
    }

    /**
     * Имена колонок сущности — в порядке объявления полей.
     *
     * Нужны, чтобы понять, какие индексы строить и как читать строку обратно.
     */
    fun columns(descriptor: SerialDescriptor): List<String> =
        (0 until descriptor.elementsCount).map { descriptor.getElementName(it) }

    /** Скалярное ли поле: примитив, строка, enum или nullable от них. */
    fun isScalar(descriptor: SerialDescriptor, index: Int): Boolean {
        var d = descriptor.getElementDescriptor(index)
        if (d.isNullable) {
            // Nullable<T> — это обёртка; фактический тип лежит внутри.
            d = d.getElementDescriptor(0)
        }
        return when (d.kind) {
            is PrimitiveKind -> true
            kotlinx.serialization.descriptors.SerialKind.ENUM -> true
            else -> false
        }
    }
}
