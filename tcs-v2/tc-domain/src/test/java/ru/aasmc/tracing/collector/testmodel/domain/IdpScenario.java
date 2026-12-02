package ru.aasmc.tracing.collector.testmodel.domain;

import java.time.Instant;
import java.util.List;
import ru.aasmc.tracing.collector.domain.operation.BusinessOperationDefinition;
import ru.aasmc.tracing.collector.domain.operation.Correlation;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/**
 * Пользователь {@code u-42} входит в книжный магазин через провайдера идентификации за три запроса, каждый из
 * которых — отдельный трейс:
 *
 * <ol>
 *   <li>T1, пароль: начинается сессия аутентификации {@code as-777};
 *   <li>T2, второй фактор в той же сессии, который выдаёт авторизационный код (хранится как его SHA-256);
 *   <li>T3, книжный магазин обменивает код на токен.
 * </ol>
 *
 * T1 и T3 не разделяют ни одного значения ключей {@link #IDP_LOGIN}; их соединяет T2. Каждый трейс также несёт
 * {@code user_id}, а некоторые — {@code client_id}: ключи, которые ищутся, но не входят в определение.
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

    /** Искомые значения T1, T2 и T3. */
    public static List<Correlation> allStored() {
        return concat(List.of(t1(), t2(), t3()));
    }

    /** T3 уже сохранён, а T2 ещё нет: его запись всё ещё в пути. */
    public static List<Correlation> t3BeforeT2() {
        return concat(List.of(t1(), t3()));
    }

    /** T1 уже вышел из окна хранения. */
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
