package ru.aasmc.opentelemetrydemo.audit;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import ru.aasmc.tracing.starter.TraceAttribute;
import ru.aasmc.tracing.starter.TraceAttributes;

@Service
public class AuditService {

    private static final int MAX_EVENTS = 1_000;

    private final Deque<SecurityEvent> events = new ArrayDeque<>();

    public record LoginEventRequest(
            String eventType, String userId, String clientId, String authSessionId, String factor) {
        public LoginEventRequest {
            eventType = required(eventType, "eventType");
            userId = required(userId, "userId");
            clientId = required(clientId, "clientId");
            authSessionId = required(authSessionId, "authSessionId");
            factor = required(factor, "factor");
        }
    }

    /** @param userId идентификатор пользователя; {@code null}, если отклонённый код не связан с пользователем. */
    public record TokenEventRequest(
            String eventType, @Nullable String userId, String clientId, String authorizationCodeHash) {
        public TokenEventRequest {
            eventType = required(eventType, "eventType");
            clientId = required(clientId, "clientId");
            authorizationCodeHash = required(authorizationCodeHash, "authorizationCodeHash");
        }
    }

    /** @param userId идентификатор пользователя; {@code null}, если событие не связано с пользователем. */
    public record SecurityEvent(
            String eventId,
            Instant occurredAt,
            String eventType,
            @Nullable String userId,
            String clientId,
            String correlationKey,
            String correlationValue) {
        public SecurityEvent {
            Objects.requireNonNull(eventId, "eventId is required");
            Objects.requireNonNull(occurredAt, "occurredAt is required");
            Objects.requireNonNull(eventType, "eventType is required");
            Objects.requireNonNull(clientId, "clientId is required");
            Objects.requireNonNull(correlationKey, "correlationKey is required");
            Objects.requireNonNull(correlationValue, "correlationValue is required");
        }
    }

    @TraceAttributes({
        @TraceAttribute(key = "user_id", value = "#request.userId"),
        @TraceAttribute(key = "client_id", value = "#request.clientId"),
        @TraceAttribute(key = "idp.auth_session_id", value = "#request.authSessionId"),
        @TraceAttribute(key = "auth.factor", value = "#request.factor"),
        @TraceAttribute(key = "audit.event_type", value = "#request.eventType")
    })
    public synchronized SecurityEvent recordLogin(LoginEventRequest request) {
        return append(new SecurityEvent(
                UUID.randomUUID().toString(),
                Instant.now(),
                request.eventType(),
                request.userId(),
                request.clientId(),
                "idp.auth_session_id",
                request.authSessionId()));
    }

    @TraceAttributes({
        @TraceAttribute(key = "user_id", value = "#request.userId"),
        @TraceAttribute(key = "client_id", value = "#request.clientId"),
        @TraceAttribute(key = "oauth.authorization_code", value = "#request.authorizationCodeHash"),
        @TraceAttribute(key = "audit.event_type", value = "#request.eventType")
    })
    public synchronized SecurityEvent recordToken(TokenEventRequest request) {
        return append(new SecurityEvent(
                UUID.randomUUID().toString(),
                Instant.now(),
                request.eventType(),
                request.userId(),
                request.clientId(),
                "oauth.authorization_code",
                request.authorizationCodeHash()));
    }

    public synchronized List<SecurityEvent> events() {
        return List.copyOf(events);
    }

    private SecurityEvent append(SecurityEvent event) {
        if (events.size() == MAX_EVENTS) {
            events.removeFirst();
        }
        events.addLast(event);
        return event;
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
