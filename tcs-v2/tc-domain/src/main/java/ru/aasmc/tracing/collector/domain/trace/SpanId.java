package ru.aasmc.tracing.collector.domain.trace;

import static ru.aasmc.tracing.collector.domain.DomainViolationException.require;

import java.nio.ByteBuffer;
import java.util.HexFormat;
import java.util.Optional;
import ru.aasmc.tracing.collector.domain.ViolationCode;

/**
 * 64-битный W3C span id. Его текстовая форма — 16 шестнадцатеричных символов в нижнем регистре; в PostgreSQL это
 * знаковый {@code bigint}, поэтому идентификаторы от {@code 8000000000000000} и выше хранятся как отрицательные
 * числа. Отображение обратимо.
 *
 * <p>Никогда не ноль ({@code INVALID_SPAN_ID}). {@link #compareTo} упорядочивает идентификаторы как беззнаковые
 * числа.
 *
 * @param value 64 бита как знаковый long
 */
public record SpanId(long value) implements Comparable<SpanId> {

    private static final int BYTES = 8;
    private static final int HEX_LENGTH = 16;

    public SpanId {
        require(value != 0, ViolationCode.INVALID_SPAN_ID, "span id is zero");
    }

    /**
     * Идентификатор в бинарной форме OTLP.
     *
     * @throws ru.aasmc.tracing.collector.domain.DomainViolationException {@code INVALID_SPAN_ID}, если
     *     {@code bytes} не содержит ровно 8 байт либо состоит из одних нулей
     */
    public static SpanId fromBytes(byte[] bytes) {
        require(bytes.length == BYTES, ViolationCode.INVALID_SPAN_ID, "span id is not " + BYTES + " bytes");
        return new SpanId(ByteBuffer.wrap(bytes).getLong());
    }

    /**
     * Родитель спана в бинарной форме OTLP. У корневого спана его нет: OTLP отправляет пустой массив, а некоторые
     * производители отправляют 8 нулевых байтов; оба случая дают пустой результат. Всё остальное читается как в
     * {@link #fromBytes}.
     */
    public static Optional<SpanId> parentFromBytes(byte[] bytes) {
        if (bytes.length == 0
                || (bytes.length == BYTES && ByteBuffer.wrap(bytes).getLong() == 0)) {
            return Optional.empty();
        }
        return Optional.of(fromBytes(bytes));
    }

    /**
     * Разбирает 16 шестнадцатеричных символов; верхний регистр допускается.
     *
     * @throws ru.aasmc.tracing.collector.domain.DomainViolationException {@code INVALID_SPAN_ID} при неверной длине,
     *     не-шестнадцатеричном символе или всех нулях
     */
    public static SpanId parse(String hex) {
        require(
                hex.length() == HEX_LENGTH && hex.chars().allMatch(HexFormat::isHexDigit),
                ViolationCode.INVALID_SPAN_ID,
                "not a span id: " + hex);
        return new SpanId(HexFormat.fromHexDigitsToLong(hex));
    }

    /** 16 шестнадцатеричных символов в нижнем регистре. */
    public String toHex() {
        return HexFormat.of().toHexDigits(value);
    }

    @Override
    public int compareTo(SpanId other) {
        return Long.compareUnsigned(value, other.value);
    }

    /** То же, что и {@link #toHex()}. */
    @Override
    public String toString() {
        return toHex();
    }
}
