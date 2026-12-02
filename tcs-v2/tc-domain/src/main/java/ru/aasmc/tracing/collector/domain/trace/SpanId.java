package ru.aasmc.tracing.collector.domain.trace;

import static ru.aasmc.tracing.collector.domain.DomainViolationException.require;

import java.nio.ByteBuffer;
import java.util.HexFormat;
import java.util.Optional;
import ru.aasmc.tracing.collector.domain.ViolationCode;

/**
 * A 64-bit W3C span id. Its text form is 16 lowercase hex characters; in PostgreSQL it is a signed {@code bigint}, so
 * ids from {@code 8000000000000000} up are stored as negative numbers. The mapping is lossless.
 *
 * <p>Never zero ({@code INVALID_SPAN_ID}). {@link #compareTo} orders ids as unsigned numbers.
 *
 * @param value the 64 bits as a signed long
 */
public record SpanId(long value) implements Comparable<SpanId> {

    private static final int BYTES = 8;
    private static final int HEX_LENGTH = 16;

    public SpanId {
        require(value != 0, ViolationCode.INVALID_SPAN_ID, "span id is zero");
    }

    /**
     * The id in OTLP's binary form.
     *
     * @throws ru.aasmc.tracing.collector.domain.DomainViolationException {@code INVALID_SPAN_ID} unless
     *     {@code bytes} has exactly 8 bytes, not all zero
     */
    public static SpanId fromBytes(byte[] bytes) {
        require(bytes.length == BYTES, ViolationCode.INVALID_SPAN_ID, "span id is not " + BYTES + " bytes");
        return new SpanId(ByteBuffer.wrap(bytes).getLong());
    }

    /**
     * The parent of a span in OTLP's binary form. A root span has none: OTLP sends an empty array, and some producers
     * send 8 zero bytes; both give an empty result. Anything else is read like {@link #fromBytes}.
     */
    public static Optional<SpanId> parentFromBytes(byte[] bytes) {
        if (bytes.length == 0
                || (bytes.length == BYTES && ByteBuffer.wrap(bytes).getLong() == 0)) {
            return Optional.empty();
        }
        return Optional.of(fromBytes(bytes));
    }

    /**
     * Parses 16 hex characters; upper case is accepted.
     *
     * @throws ru.aasmc.tracing.collector.domain.DomainViolationException {@code INVALID_SPAN_ID} for a wrong length, a
     *     non-hex character or all zeros
     */
    public static SpanId parse(String hex) {
        require(
                hex.length() == HEX_LENGTH && hex.chars().allMatch(HexFormat::isHexDigit),
                ViolationCode.INVALID_SPAN_ID,
                "not a span id: " + hex);
        return new SpanId(HexFormat.fromHexDigitsToLong(hex));
    }

    /** 16 lowercase hex characters. */
    public String toHex() {
        return HexFormat.of().toHexDigits(value);
    }

    @Override
    public int compareTo(SpanId other) {
        return Long.compareUnsigned(value, other.value);
    }

    /** Same as {@link #toHex()}. */
    @Override
    public String toString() {
        return toHex();
    }
}
