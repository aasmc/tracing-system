package ru.aasmc.tracing.collector.query;

import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.time.Duration;
import java.time.Instant;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
import ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.collector.testmodel.domain.IdpScenario;
import ru.aasmc.tracing.testinfra.TestIds;
import ru.aasmc.tracing.testinfra.TestRoles;

/**
 * Переиспользуемая фикстура сценария входа через провайдера идентификации: три трейса, связанные общими
 * значениями поисковых ключей, — пароль (сессия), второй фактор (сессия и авторизационный код, завершился
 * ошибкой), обмен кода на токен (код). Значения уникальны на вызов, поэтому фикстуры разных тестов не
 * пересекаются в общем контейнере. Запись идёт настоящим {@link SpanBatchWriter} под ролью {@code tc_ingester},
 * партиции создаются боевым путём; после вызова роль потока — снова {@code tc_query}.
 */
final class IdpLoginFixture {

    private static final Duration WIDTH = Duration.ofMinutes(10);

    private final SpanBatchWriter writer;
    private final PartitionRepository partitions;

    IdpLoginFixture(SpanBatchWriter writer, PartitionRepository partitions) {
        this.writer = writer;
        this.partitions = partitions;
    }

    /** Записывает три трейса входа, начинающиеся в {@code day}, и возвращает их идентификаторы и значения. */
    Login seed(Instant day) {
        TestRoles.asIngester();
        try {
            new TestPartitions(partitions).ensure(day, day.plus(Duration.ofHours(1)), WIDTH);
            Login login = new Login(
                    TestTraces.traceId(),
                    TestTraces.traceId(),
                    TestTraces.traceId(),
                    TestIds.name("as"),
                    TestIds.name("code"),
                    TestIds.name("u"),
                    TestIds.name("client"),
                    TestTraces.spanId(),
                    TestTraces.spanId(),
                    TestTraces.spanId());
            writer.write(IngestBatchBuilder.aBatch()
                    .receivedAt(day.plus(Duration.ofMinutes(5)))
                    .searchableKeys(IdpScenario.SESSION_KEY, IdpScenario.CODE_KEY, "user_id", "client_id")
                    .span(
                            aSpan().traceId(login.t1())
                                    .spanId(login.s1().toHex())
                                    .name("POST /login")
                                    .start(day)
                                    .duration(Duration.ofSeconds(1))
                                    .attributes(attributes()
                                            .put(IdpScenario.SESSION_KEY, login.session())
                                            .put("user_id", login.user())
                                            .put("client_id", login.client())
                                            .build())
                                    .build(),
                            "idp-gateway")
                    .span(
                            aSpan().traceId(login.t2())
                                    .spanId(login.s2().toHex())
                                    .name("POST /login/otp")
                                    .start(day.plusSeconds(20))
                                    .duration(Duration.ofSeconds(1))
                                    .error()
                                    .attributes(attributes()
                                            .put(IdpScenario.SESSION_KEY, login.session())
                                            .put(IdpScenario.CODE_KEY, login.code())
                                            .put("user_id", login.user())
                                            .build())
                                    .build(),
                            "idp-auth")
                    .span(
                            aSpan().traceId(login.t3())
                                    .spanId(login.s3().toHex())
                                    .name("POST /oauth/token")
                                    .start(day.plusSeconds(40))
                                    .duration(Duration.ofSeconds(1))
                                    .attributes(attributes()
                                            .put(IdpScenario.CODE_KEY, login.code())
                                            .put("client_id", login.client())
                                            .put("user_id", login.user())
                                            .build())
                                    .build(),
                            "bookstore")
                    .build());
            return login;
        } finally {
            TestRoles.asQuery();
        }
    }

    /** Идентификаторы и значения одного записанного сценария входа. */
    record Login(
            TraceId t1,
            TraceId t2,
            TraceId t3,
            String session,
            String code,
            String user,
            String client,
            SpanId s1,
            SpanId s2,
            SpanId s3) {}
}
