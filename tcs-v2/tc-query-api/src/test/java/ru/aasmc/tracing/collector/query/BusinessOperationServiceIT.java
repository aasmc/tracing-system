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
import ru.aasmc.tracing.collector.domain.DomainViolationException;
import ru.aasmc.tracing.collector.domain.ViolationCode;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.operation.OperationLinker;
import ru.aasmc.tracing.collector.domain.operation.WalkStart;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.OperationProjectionRepository;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;
import ru.aasmc.tracing.collector.persistence.SpanBatchWriter;
import ru.aasmc.tracing.collector.persistence.TraceAttributeLinks;
import ru.aasmc.tracing.collector.testmodel.db.IngestBatchBuilder;
import ru.aasmc.tracing.collector.testmodel.domain.IdpScenario;
import ru.aasmc.tracing.testinfra.TestIds;
import ru.aasmc.tracing.testinfra.TestRoles;

@QueryApiIT(
        properties = {
            "tcs.business-operations.max-traces=3",
            "tcs.operation-projection.batch-size=1000",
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

    private static final Instant DAY = Instant.parse("2035-05-01T00:00:00Z");

    private final BusinessOperationService service;
    private final SpanBatchWriter writer;
    private final PartitionRepository partitions;
    private final IdpLoginFixture fixture;
    private final OperationProjector projector;
    private final OperationProjectionRepository projection;
    private final BusinessOperationProperties definitions;
    private final TraceAttributeLinks links;

    BusinessOperationServiceIT(
            BusinessOperationService service,
            SpanBatchWriter writer,
            PartitionRepository partitions,
            OperationProjector projector,
            OperationProjectionRepository projection,
            BusinessOperationProperties definitions,
            TraceAttributeLinks links) {
        this.service = service;
        this.writer = writer;
        this.partitions = partitions;
        this.fixture = new IdpLoginFixture(writer, partitions);
        this.projector = projector;
        this.projection = projection;
        this.definitions = definitions;
        this.links = links;
    }

    @BeforeEach
    void queryRole() {
        TestRoles.asQuery();
        ProjectionTestSupport.reset(projection, definitions);
    }

    @AfterEach
    void clearRole() {
        TestRoles.clear();
    }

    @Test
    @DisplayName("операция от значения связывает все три трейса входа с их связывающими значениями")
    void given_loginTraces_when_operationFromValue_then_allLinked() {
        IdpLoginFixture.Login login = fixture.seed(DAY);
        projector.runOnce();

        BusinessOperationView view =
                service.operation("idp.login", new KeyValue(IdpScenario.SESSION_KEY, login.session()));

        assertThat(view.definition()).isEqualTo("idp.login");
        assertThat(view.primaryValues()).containsExactly(login.session());
        assertThat(view.start()).isEqualTo(DAY);
        assertThat(view.end()).isEqualTo(DAY.plusSeconds(41));
        assertThat(view.hasErrors()).isTrue();
        assertThat(view.important()).isFalse();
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
        IdpLoginFixture.Login login = fixture.seed(DAY);
        projector.runOnce();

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
        IdpLoginFixture.Login login = fixture.seed(DAY);
        projector.runOnce();
        List<TraceId> all = new ArrayList<>(List.of(login.t1(), login.t2(), login.t3()));
        for (int i = 0; i < 4; i++) {
            all.add(seedSpanWithUser(login.user(), DAY.plusSeconds(50 + i)));
        }
        List<String> smallestThree = all.stream()
                .sorted(Comparator.naturalOrder())
                .limit(3)
                .map(TraceId::toHex)
                .toList();
        assertThat(new OperationLinker(links, definitions.walkLimits())
                        .link(
                                definitions.definition("user.journey").orElseThrow(),
                                new WalkStart.FromValue(new KeyValue("user_id", login.user())))
                        .truncated())
                .isTrue();
        assertThat(projector.runOnce()).isGreaterThan(0);
        assertThat(projection.findByCorrelation("user.journey", new KeyValue("user_id", login.user())))
                .hasValueSatisfying(
                        operation -> assertThat(operation.truncated()).isTrue());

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
        assertThat(view.important()).isFalse();
    }

    @Test
    @DisplayName("определения показывают свои ключи и помечают никогда не индексированные")
    void given_configuredDefinitions_when_listed_then_keysMarkedByPresence() {
        fixture.seed(DAY);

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

    private TraceId seedSpanWithUser(String user, Instant start) {
        TraceId traceId = TestTraces.traceId();
        Instant receivedAt = start.plus(Duration.ofMinutes(5));
        TestRoles.asIngester();
        writer.write(IngestBatchBuilder.aBatch()
                .receivedAt(receivedAt)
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
}
