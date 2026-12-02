package ru.aasmc.tracing.collector.query;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import ru.aasmc.tracing.collector.domain.DomainViolationException;
import ru.aasmc.tracing.collector.domain.ViolationCode;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
import ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.collector.testmodel.domain.IdpScenario;
import ru.aasmc.tracing.testinfra.TestIds;
import ru.aasmc.tracing.testinfra.TestRoles;

@QueryApiIT(
        properties = {
            "tcs.business-operations.max-traces=3",
            "tcs.business-operations.max-rounds=8",
            "tcs.business-operations.definitions[0].name=idp.login",
            "tcs.business-operations.definitions[0].description=One end-user login at the IdP",
            "tcs.business-operations.definitions[0].keys[0]=" + IdpScenario.SESSION_KEY,
            "tcs.business-operations.definitions[0].keys[1]=" + IdpScenario.CODE_KEY,
            "tcs.business-operations.definitions[1].name=client.activity",
            "tcs.business-operations.definitions[1].keys[0]=client_id",
            "tcs.business-operations.definitions[2].name=user.journey",
            "tcs.business-operations.definitions[2].keys[0]=user_id",
            "tcs.business-operations.definitions[3].name=never.op",
            "tcs.business-operations.definitions[3].keys[0]=tcs.test.never-indexed"
        })
class BusinessOperationServiceIT {

    private static final Duration WIDTH = Duration.ofMinutes(10);
    private static final Instant DAY = Instant.parse("2035-05-01T00:00:00Z");

    private final BusinessOperationService service;
    private final SpanBatchWriter writer;
    private final PartitionRepository partitions;

    @Autowired
    BusinessOperationServiceIT(
            BusinessOperationService service, SpanBatchWriter writer, PartitionRepository partitions) {
        this.service = service;
        this.writer = writer;
        this.partitions = partitions;
    }

    @BeforeEach
    void queryRole() {
        TestRoles.asQuery();
    }

    @AfterEach
    void clearRole() {
        TestRoles.clear();
    }

    @Test
    @DisplayName("операция от значения связывает все три трейса входа с их связывающими значениями")
    void given_loginTraces_when_operationFromValue_then_allLinked() {
        Login login = seedLogin();

        BusinessOperationView view =
                service.operation("idp.login", new KeyValue(IdpScenario.SESSION_KEY, login.session()));

        assertThat(view.definition()).isEqualTo("idp.login");
        assertThat(view.primaryValues()).containsExactly(login.session());
        assertThat(view.start()).isEqualTo(DAY);
        assertThat(view.end()).isEqualTo(DAY.plusSeconds(41));
        assertThat(view.hasErrors()).isTrue();
        assertThat(view.truncated()).isFalse();
        assertThat(view.traces())
                .extracting(trace -> trace.summary().traceId())
                .containsExactly(
                        login.t1().toHex(), login.t2().toHex(), login.t3().toHex());
        assertThat(view.traces().get(0).linkingValues())
                .containsExactly(new BusinessOperationView.LinkingValue(
                        IdpScenario.SESSION_KEY, login.session(), login.s1().toHex()));
        assertThat(view.traces().get(1).linkingValues())
                .containsExactlyInAnyOrder(
                        new BusinessOperationView.LinkingValue(
                                IdpScenario.SESSION_KEY,
                                login.session(),
                                login.s2().toHex()),
                        new BusinessOperationView.LinkingValue(
                                IdpScenario.CODE_KEY, login.code(), login.s2().toHex()));
        assertThat(view.traces().get(2).linkingValues())
                .containsExactly(new BusinessOperationView.LinkingValue(
                        IdpScenario.CODE_KEY, login.code(), login.s3().toHex()));
    }

    @Test
    @DisplayName("операции трейса покрывают каждое определение, в котором он участвует, по имени")
    void given_traceInTwoOperations_when_operationsOfTrace_then_bothByName() {
        Login login = seedLogin();

        List<BusinessOperationView> ofT3 = service.operationsOf(login.t3());

        assertThat(ofT3)
                .extracting(BusinessOperationView::definition)
                .containsExactly("client.activity", "idp.login", "user.journey");
        assertThat(ofT3.get(0).traces())
                .extracting(trace -> trace.summary().traceId())
                .containsExactly(login.t1().toHex(), login.t3().toHex());
        assertThat(ofT3.get(1).traces()).hasSize(3);
        assertThat(ofT3.get(2).traces()).hasSize(3);

        assertThat(service.operationsOf(login.t2()))
                .extracting(BusinessOperationView::definition)
                .containsExactly("idp.login", "user.journey");
    }

    @Test
    @DisplayName("трейс, не участвующий ни в одной операции, даёт пустой список")
    void given_unrelatedTrace_when_operationsOfTrace_then_empty() {
        assertThat(service.operationsOf(TestTraces.traceId())).isEmpty();
    }

    @Test
    @DisplayName(
            "значение-хаб останавливается на лимите трейсов, оставляет наименьшие идентификаторы и помечается обрезанным")
    void given_hubValue_when_operationFromValue_then_truncatedToSmallestIds() {
        Login login = seedLogin();
        List<TraceId> all = new ArrayList<>(List.of(login.t1(), login.t2(), login.t3()));
        for (int i = 0; i < 4; i++) {
            all.add(seedSpanWithUser(login.user(), DAY.plusSeconds(50 + i)));
        }
        List<String> smallestThree = all.stream()
                .sorted(Comparator.naturalOrder())
                .limit(3)
                .map(TraceId::toHex)
                .toList();

        BusinessOperationView view = service.operation("user.journey", new KeyValue("user_id", login.user()));

        assertThat(view.truncated()).isTrue();
        assertThat(view.traces())
                .extracting(trace -> trace.summary().traceId())
                .containsExactlyInAnyOrderElementsOf(smallestThree);
        // представление упорядочивает трейсы по времени начала, а не по идентификатору
        assertThat(view.traces())
                .extracting(trace -> trace.summary().start())
                .isSortedAccordingTo(Comparator.naturalOrder());
    }

    @Test
    @DisplayName("неизвестное определение и чужой ключ сообщаются со своими кодами")
    void given_badLookup_when_operation_then_reported() {
        assertThatThrownBy(() -> service.operation("no.such.definition", new KeyValue(IdpScenario.SESSION_KEY, "x")))
                .isInstanceOfSatisfying(
                        QueryViolationException.class,
                        exception -> assertThat(exception.code()).isEqualTo(QueryErrorCode.UNKNOWN_DEFINITION));
        assertThatThrownBy(() -> service.operation("idp.login", new KeyValue("user_id", "u-42")))
                .isInstanceOfSatisfying(
                        DomainViolationException.class,
                        exception -> assertThat(exception.code()).isEqualTo(ViolationCode.KEY_NOT_IN_DEFINITION));
    }

    @Test
    @DisplayName("значение, которого нет ни у кого, даёт пустую операцию без временных границ")
    void given_unmatchedValue_when_operationFromValue_then_emptyOperation() {
        BusinessOperationView view =
                service.operation("idp.login", new KeyValue(IdpScenario.SESSION_KEY, TestIds.name("as")));

        assertThat(view.definition()).isEqualTo("idp.login");
        assertThat(view.traces()).isEmpty();
        assertThat(view.primaryValues()).isEmpty();
        assertThat(view.start()).isNull();
        assertThat(view.end()).isNull();
        assertThat(view.hasErrors()).isFalse();
        assertThat(view.truncated()).isFalse();
    }

    @Test
    @DisplayName("определения показывают свои ключи и помечают никогда не индексированные")
    void given_configuredDefinitions_when_listed_then_keysMarkedByPresence() {
        seedLogin();

        List<BusinessOperationDefinitionView> definitions = service.definitions();

        assertThat(definitions)
                .extracting(BusinessOperationDefinitionView::name)
                .containsExactlyInAnyOrder("idp.login", "client.activity", "user.journey", "never.op");
        BusinessOperationDefinitionView login = definitions.stream()
                .filter(definition -> definition.name().equals("idp.login"))
                .findFirst()
                .orElseThrow();
        assertThat(login.description()).isEqualTo("One end-user login at the IdP");
        assertThat(login.keys())
                .containsExactly(
                        new BusinessOperationDefinitionView.Key(IdpScenario.SESSION_KEY, true),
                        new BusinessOperationDefinitionView.Key(IdpScenario.CODE_KEY, true));
        BusinessOperationDefinitionView never = definitions.stream()
                .filter(definition -> definition.name().equals("never.op"))
                .findFirst()
                .orElseThrow();
        assertThat(never.keys())
                .containsExactly(new BusinessOperationDefinitionView.Key("tcs.test.never-indexed", false));
    }

    /**
     * Три трейса входа через провайдера идентификации с уникальными значениями: пароль (сессия), второй фактор
     * (сессия и код, завершился ошибкой), обмен кода на токен (код).
     */
    private Login seedLogin() {
        TestRoles.asIngester();
        new TestPartitions(partitions).ensure(DAY, DAY.plus(Duration.ofHours(1)), WIDTH);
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
                .receivedAt(DAY.plus(Duration.ofMinutes(5)))
                .searchableKeys(IdpScenario.SESSION_KEY, IdpScenario.CODE_KEY, "user_id", "client_id")
                .span(
                        aSpan().traceId(login.t1())
                                .spanId(login.s1().toHex())
                                .name("POST /login")
                                .start(DAY)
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
                                .start(DAY.plusSeconds(20))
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
                                .start(DAY.plusSeconds(40))
                                .duration(Duration.ofSeconds(1))
                                .attributes(attributes()
                                        .put(IdpScenario.CODE_KEY, login.code())
                                        .put("client_id", login.client())
                                        .put("user_id", login.user())
                                        .build())
                                .build(),
                        "bookstore")
                .build());
        TestRoles.asQuery();
        return login;
    }

    private TraceId seedSpanWithUser(String user, Instant start) {
        TestRoles.asIngester();
        TraceId traceId = TestTraces.traceId();
        writer.write(IngestBatchBuilder.aBatch()
                .receivedAt(start.plus(Duration.ofMinutes(5)))
                .searchableKeys("user_id")
                .span(
                        aSpan().traceId(traceId)
                                .spanId(TestTraces.spanId().toHex())
                                .name("GET /profile")
                                .start(start)
                                .duration(Duration.ofSeconds(1))
                                .attributes(attributes().put("user_id", user).build())
                                .build(),
                        "profile")
                .build());
        TestRoles.asQuery();
        return traceId;
    }

    private record Login(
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
