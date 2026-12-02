package ru.aasmc.tracing.collector.domain.trace;

import static ru.aasmc.tracing.collector.domain.DomainViolationException.require;

import java.nio.ByteBuffer;
import java.util.HexFormat;
import java.util.UUID;
import ru.aasmc.tracing.collector.domain.ViolationCode;

/**
 * A 128-bit W3C trace id. Its text form is 32 lowercase hex characters; in PostgreSQL it is a {@code uuid} with the
 * same 128 bits.
 *
 * <p>Never all zeros ({@code INVALID_TRACE_ID}). {@link #compareTo} orders ids as unsigned bytes, the order PostgreSQL
 * uses for {@code uuid}.
 *
 * @param high the most significant 64 bits
 * @param low the least significant 64 bits
 */
public record TraceId(long high, long low) implements Comparable<TraceId> {

    private static final int BYTES = 16;
    private static final int HEX_LENGTH = 32;

    public TraceId {
        require(high != 0 || low != 0, ViolationCode.INVALID_TRACE_ID, "trace id is all zeros");
    }

    /**
     * The id in OTLP's binary form.
     *
     * @throws ru.aasmc.tracing.collector.domain.DomainViolationException {@code INVALID_TRACE_ID} unless
     *     {@code bytes} has exactly 16 bytes, not all zero
     */
    public static TraceId fromBytes(byte[] bytes) {
        require(bytes.length == BYTES, ViolationCode.INVALID_TRACE_ID, "trace id is not " + BYTES + " bytes");
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        return new TraceId(buffer.getLong(), buffer.getLong());
    }

    /**
     * Parses 32 hex characters; upper case is accepted.
     *
     * @throws ru.aasmc.tracing.collector.domain.DomainViolationException {@code INVALID_TRACE_ID} for a wrong length, a
     *     non-hex character or all zeros
     */
    public static TraceId parse(String hex) {
        require(
                hex.length() == HEX_LENGTH && hex.chars().allMatch(HexFormat::isHexDigit),
                ViolationCode.INVALID_TRACE_ID,
                "not a trace id: " + hex);
        return new TraceId(
                HexFormat.fromHexDigitsToLong(hex, 0, 16), HexFormat.fromHexDigitsToLong(hex, 16, HEX_LENGTH));
    }

    /** The id with the same 128 bits as {@code uuid}. */
    public static TraceId fromUuid(UUID uuid) {
        return new TraceId(uuid.getMostSignificantBits(), uuid.getLeastSignificantBits());
    }

    /** The same 128 bits as a {@link UUID}; not a versioned UUID. */
    public UUID toUuid() {
        return new UUID(high, low);
    }

    /** 32 lowercase hex characters. */
    public String toHex() {
        HexFormat hex = HexFormat.of();
        return hex.toHexDigits(high) + hex.toHexDigits(low);
    }

    @Override
    public int compareTo(TraceId other) {
        int byHigh = Long.compareUnsigned(high, other.high);
        return byHigh != 0 ? byHigh : Long.compareUnsigned(low, other.low);
    }

    /** Same as {@link #toHex()}. */
    @Override
    public String toString() {
        return toHex();
    }
}
