package ru.aasmc.tracing.collector.query;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import ru.aasmc.tracing.collector.persistence.ImportantOperationPosition;

/** Непрозрачный keyset-курсор по времени начала и UUID операции. */
record OperationCursor(ImportantOperationPosition position) {

    OperationCursor {
        Objects.requireNonNull(position, "position");
    }

    static OperationCursor parse(String encoded) {
        try {
            String decoded = new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
            int separator = decoded.lastIndexOf(':');
            if (separator < 1) {
                throw invalid(encoded, null);
            }
            return new OperationCursor(new ImportantOperationPosition(
                    Instant.parse(decoded.substring(0, separator)), UUID.fromString(decoded.substring(separator + 1))));
        } catch (IllegalArgumentException | DateTimeParseException exception) {
            throw invalid(encoded, exception);
        }
    }

    String encode() {
        String value = position.startedAt() + ":" + position.operationId();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static QueryViolationException invalid(String encoded, @Nullable Throwable cause) {
        String message = "operation cursor does not decode: " + encoded;
        return cause == null
                ? new QueryViolationException(QueryErrorCode.INVALID_CURSOR, message)
                : new QueryViolationException(QueryErrorCode.INVALID_CURSOR, message, cause);
    }
}
