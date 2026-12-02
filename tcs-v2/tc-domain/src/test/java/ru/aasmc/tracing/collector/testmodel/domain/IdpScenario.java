package ru.aasmc.tracing.collector.testmodel.domain;

import java.time.Instant;
import java.util.List;
import ru.aasmc.tracing.collector.domain.operation.BusinessOperationDefinition;
import ru.aasmc.tracing.collector.domain.operation.Correlation;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/**
 * User {@code u-42} logs in to the book store through the identity provider in three requests, each its own trace:
 *
 * <ol>
 *   <li>T1, password: auth session {@code as-777} starts;
 *   <li>T2, second factor in the same session, which issues an authorization code (stored as its SHA-256);
 *   <li>T3, the book store exchanges the code for a token.
 * </ol>
 *
 * T1 and T3 share no value of {@link #IDP_LOGIN}'s keys; T2 connects them. Every trace also carries {@code user_id}
 * and some carry {@code client_id}, keys that are searchable but not part of the definition.
 */
public final class IdpScenario {

    public static final String SESSION_KEY = "idp.auth_session_id";
    public static final String CODE_KEY = "oauth.authorization_code";
    public static final String SESSION = "as-777";
    public static final String CODE = "c0de5e1f8a4b2c9d7e3f1a6b5c4d3e2f1a0b9c8d7e6f5a4b3c2d1e0f9a8b7c6d";

    public static final KeyValue SESSION_VALUE = new KeyValue(SESSION_KEY, SESSION);
    public static final KeyValue CODE_VALUE = new KeyValue(CODE_KEY, CODE);

    public static final BusinessOperationDefinition IDP_LOGIN = new BusinessOperationDefinition(
            "idp.login",
            "One end-user login at the IdP: password, second factor, code-to-token exchange",
            List.of(SESSION_KEY, CODE_KEY));

    public static final TraceId T1 = DomainIds.traceId("4bf92f3577b34da6a3ce929d0e0e4736");
    public static final TraceId T2 = DomainIds.traceId("0af7651916cd43dd8448eb211c80319c");
    public static final TraceId T3 = DomainIds.traceId("b7ad6b7169203331b7ad6b7169203331");

    public static final SpanId T1_SPAN = DomainIds.spanId("a3ce929d0e0e4736");
    public static final SpanId T2_SPAN = DomainIds.spanId("00f067aa0ba902b7");
    private static final SpanId T3_SPAN = DomainIds.spanId("e457b5a2e4d86bd1");

    private static final Instant T1_START = Instant.parse("2026-11-28T09:15:02.130Z");
    private static final Instant T2_START = Instant.parse("2026-11-28T09:15:20.500Z");
    private static final Instant T3_START = Instant.parse("2026-11-28T09:15:40.000Z");

    private IdpScenario() {}

    /** The searchable values of T1, T2 and T3. */
    public static List<Correlation> allStored() {
        return concat(List.of(t1(), t2(), t3()));
    }

    /** T3 has been stored, T2 not yet: its record is still on the way. */
    public static List<Correlation> t3BeforeT2() {
        return concat(List.of(t1(), t3()));
    }

    /** T1 has already left the retention window. */
    public static List<Correlation> t1Expired() {
        return concat(List.of(t2(), t3()));
    }

    private static List<Correlation> t1() {
        return List.of(
                new Correlation(T1, T1_SPAN, SESSION_KEY, SESSION, T1_START),
                new Correlation(T1, T1_SPAN, "user_id", "u-42", T1_START),
                new Correlation(T1, T1_SPAN, "client_id", "bookstore", T1_START));
    }

    private static List<Correlation> t2() {
        return List.of(
                new Correlation(T2, T2_SPAN, SESSION_KEY, SESSION, T2_START),
                new Correlation(T2, T2_SPAN, CODE_KEY, CODE, T2_START),
                new Correlation(T2, T2_SPAN, "user_id", "u-42", T2_START));
    }

    private static List<Correlation> t3() {
        return List.of(
                new Correlation(T3, T3_SPAN, CODE_KEY, CODE, T3_START),
                new Correlation(T3, T3_SPAN, "client_id", "bookstore", T3_START),
                new Correlation(T3, T3_SPAN, "user_id", "u-42", T3_START));
    }

    private static List<Correlation> concat(List<List<Correlation>> parts) {
        return parts.stream().flatMap(List::stream).toList();
    }
}
