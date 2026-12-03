package ru.aasmc.tracing.collector.query;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import ru.aasmc.tracing.collector.domain.DomainViolationException;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/**
 * Непрозрачный курсор постраничного поиска трейсов: последний трейс предыдущей страницы.
 *
 * <p>Клиент возвращает курсор следующей страницы как есть, не разбирая и не конструируя его: кодировка
 * (base64url без дополнения от 32 hex-символов идентификатора трейса) — внутренняя деталь, которая может
 * измениться. Позиция — идентификатор трейса, а не время: агрегаты подошедших спанов меняются от поздних
 * спанов, и страницы на их основе дублировали бы или теряли трейсы.
 *
 * @param traceId последний трейс предыдущей страницы
 */
public record Cursor(TraceId traceId) {

    public Cursor {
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
        try {
            return new Cursor(TraceId.parse(decoded));
        } catch (DomainViolationException exception) {
            throw invalid(encoded, exception);
        }
    }

    /** Кодирует курсор для передачи клиенту. */
    public String encode() {
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(traceId.toHex().getBytes(StandardCharsets.UTF_8));
    }

    private static QueryViolationException invalid(String encoded, @Nullable Throwable cause) {
        String message = "cursor does not decode: " + encoded;
        return cause == null
                ? new QueryViolationException(QueryErrorCode.INVALID_CURSOR, message)
                : new QueryViolationException(QueryErrorCode.INVALID_CURSOR, message, cause);
    }
}
