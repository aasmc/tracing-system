package ru.aasmc.tracing.collector.domain.trace;

import static ru.aasmc.tracing.collector.domain.DomainViolationException.require;

import java.nio.ByteBuffer;
import java.util.HexFormat;
import java.util.UUID;
import ru.aasmc.tracing.collector.domain.ViolationCode;

/**
 * 128-битный W3C trace id. Его текстовая форма — 32 шестнадцатеричных символа в нижнем регистре; в PostgreSQL это
 * {@code uuid} с теми же 128 битами.
 *
 * <p>Никогда не состоит из нулей ({@code INVALID_TRACE_ID}). {@link #compareTo} упорядочивает идентификаторы как
 * беззнаковые байты — в том же порядке, что PostgreSQL использует для {@code uuid}.
 *
 * @param high старшие 64 бита
 * @param low младшие 64 бита
 */
public record TraceId(long high, long low) implements Comparable<TraceId> {

    private static final int BYTES = 16;
    private static final int HEX_LENGTH = 32;

    public TraceId {
        require(high != 0 || low != 0, ViolationCode.INVALID_TRACE_ID, "trace id is all zeros");
    }

    /**
     * Идентификатор в бинарной форме OTLP.
     *
     * @throws ru.aasmc.tracing.collector.domain.DomainViolationException {@code INVALID_TRACE_ID}, если
     *     {@code bytes} не содержит ровно 16 байт либо состоит из одних нулей
     */
    public static TraceId fromBytes(byte[] bytes) {
        require(bytes.length == BYTES, ViolationCode.INVALID_TRACE_ID, "trace id is not " + BYTES + " bytes");
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        return new TraceId(buffer.getLong(), buffer.getLong());
    }

    /**
     * Разбирает 32 шестнадцатеричных символа; верхний регистр допускается.
     *
     * @throws ru.aasmc.tracing.collector.domain.DomainViolationException {@code INVALID_TRACE_ID} при неверной длине,
     *     не-шестнадцатеричном символе или всех нулях
     */
    public static TraceId parse(String hex) {
        require(
                hex.length() == HEX_LENGTH && hex.chars().allMatch(HexFormat::isHexDigit),
                ViolationCode.INVALID_TRACE_ID,
                "not a trace id: " + hex);
        return new TraceId(
                HexFormat.fromHexDigitsToLong(hex, 0, 16), HexFormat.fromHexDigitsToLong(hex, 16, HEX_LENGTH));
    }

    /** Идентификатор с теми же 128 битами, что и у {@code uuid}. */
    public static TraceId fromUuid(UUID uuid) {
        return new TraceId(uuid.getMostSignificantBits(), uuid.getLeastSignificantBits());
    }

    /** Те же 128 битов в виде {@link UUID}; это не версионированный UUID. */
    public UUID toUuid() {
        return new UUID(high, low);
    }

    /** 32 шестнадцатеричных символа в нижнем регистре. */
    public String toHex() {
        HexFormat hex = HexFormat.of();
        return hex.toHexDigits(high) + hex.toHexDigits(low);
    }

    @Override
    public int compareTo(TraceId other) {
        int byHigh = Long.compareUnsigned(high, other.high);
        return byHigh != 0 ? byHigh : Long.compareUnsigned(low, other.low);
    }

    /** То же, что и {@link #toHex()}. */
    @Override
    public String toString() {
        return toHex();
    }
}
