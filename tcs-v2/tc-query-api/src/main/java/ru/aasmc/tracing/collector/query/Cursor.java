package ru.aasmc.tracing.collector.query;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import ru.aasmc.tracing.collector.domain.DomainViolationException;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/**
 * Непрозрачный курсор постраничного поиска трейсов: позиция последней строки предыдущей страницы.
 *
 * <p>Клиент возвращает курсор следующей страницы как есть, не разбирая и не конструируя его: кодировка
 * (base64url без дополнения от пары «микросекунды эпохи времени совпадения, идентификатор трейса через
 * двоеточие») — внутренняя деталь, которая может измениться.
 *
 * @param matchedAt время совпадения последней строки предыдущей страницы
 * @param traceId трейс последней строки; разрешает равенство времён совпадения
 */
public record Cursor(Instant matchedAt, TraceId traceId) {

    private static final long MICROS_PER_SECOND = 1_000_000L;

    public Cursor {
        Objects.requireNonNull(matchedAt, "matchedAt");
        Objects.requireNonNull(traceId, "traceId");
    }

    /**
     * Разбирает курсор, выданный предыдущей страницей.
     *
     * @throws QueryViolationException {@code INVALID_CURSOR}, если строка не декодируется
     */
    public static Cursor parse(String encoded) {
        Objects.requireNonNull(encoded, "encoded");
        String decoded;
        try {
            decoded = new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException exception) {
            throw invalid(encoded, exception);
        }
        int separator = decoded.indexOf(':');
        if (separator < 0) {
            throw invalid(encoded, null);
        }
        try {
            long micros = Long.parseLong(decoded.substring(0, separator));
            TraceId traceId = TraceId.parse(decoded.substring(separator + 1));
            Instant matchedAt = Instant.ofEpochSecond(
                    Math.floorDiv(micros, MICROS_PER_SECOND), Math.floorMod(micros, MICROS_PER_SECOND) * 1_000);
            return new Cursor(matchedAt, traceId);
        } catch (NumberFormatException | DomainViolationException exception) {
            throw invalid(encoded, exception);
        }
    }

    /** Кодирует курсор для передачи клиенту. */
    public String encode() {
        long micros = Math.addExact(
                Math.multiplyExact(matchedAt.getEpochSecond(), MICROS_PER_SECOND), matchedAt.getNano() / 1_000);
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString((micros + ":" + traceId.toHex()).getBytes(StandardCharsets.UTF_8));
    }

    private static QueryViolationException invalid(String encoded, @Nullable Throwable cause) {
        String message = "cursor does not decode: " + encoded;
        return cause == null
                ? new QueryViolationException(QueryErrorCode.INVALID_CURSOR, message)
                : new QueryViolationException(QueryErrorCode.INVALID_CURSOR, message, cause);
    }
}
