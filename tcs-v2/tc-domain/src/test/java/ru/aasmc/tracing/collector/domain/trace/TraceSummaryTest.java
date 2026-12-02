package ru.aasmc.tracing.collector.domain.trace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aChildOf;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;
import static ru.aasmc.tracing.collector.testmodel.domain.Violations.assertViolation;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.aasmc.tracing.collector.domain.ViolationCode;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;
import ru.aasmc.tracing.collector.testmodel.domain.Permutations;

class TraceSummaryTest {

    private static final Instant START = Instant.parse("2026-11-28T09:15:02.130Z");

    private static final Span ROOT = aSpan().spanId("a3ce929d0e0e4736")
            .name("POST /login")
            .start(START)
            .duration(Duration.ofMillis(120))
            .build();
    private static final Span AUTH = aChildOf(ROOT, "1111111111111111")
            .name("authenticate")
            .start(START.plusMillis(10))
            .duration(Duration.ofMillis(100))
            .build();
    private static final Span USER_STORE = aChildOf(AUTH, "2222222222222222")
            .name("SELECT users")
            .start(START.plusMillis(20))
            .duration(Duration.ofMillis(5))
            .error()
            .build();
    /** Завершается позже корня: асинхронная запись аудита. */
    private static final Span AUDIT = aChildOf(ROOT, "3333333333333333")
            .name("audit")
            .start(START.plusMillis(100))
            .duration(Duration.ofMillis(400))
            .build();

    private static final List<SpanWithService> TRACE = List.of(
            new SpanWithService("idp-gateway", ROOT),
            new SpanWithService("idp-auth-service", AUTH),
            new SpanWithService("idp-user-store", USER_STORE),
            new SpanWithService("idp-auth-service", AUDIT));

    @Test
    @DisplayName("summarises root, time bounds, counts and services of a complete trace")
    void given_completeTrace_when_summarised_then_rootBoundsCountsServices() {
        TraceSummary summary = TraceSummary.of(TRACE);

        assertThat(summary.traceId()).isEqualTo(ROOT.traceId());
        assertThat(summary.rootServiceName()).isEqualTo("idp-gateway");
        assertThat(summary.rootSpanName()).isEqualTo("POST /login");
        assertThat(summary.rootSpanFound()).isTrue();
        assertThat(summary.start()).isEqualTo(START);
        assertThat(summary.end()).isEqualTo(START.plusMillis(500));
        assertThat(summary.spanCount()).isEqualTo(4);
        assertThat(summary.errorCount()).isEqualTo(1);
        assertThat(summary.serviceNames()).containsExactly("idp-auth-service", "idp-gateway", "idp-user-store");
    }

    @Test
    @DisplayName("gives the same summary for every order of the spans")
    void given_anyOrder_when_summarised_then_sameSummary() {
        TraceSummary expected = TraceSummary.of(TRACE);

        assertThat(Permutations.allOrders(TRACE))
                .allSatisfy(order -> assertThat(TraceSummary.of(order)).isEqualTo(expected));
    }

    @Test
    @DisplayName("without its root, the earliest span stands in and the root is marked as not found")
    void given_partialTrace_when_summarised_then_earliestSpanStandsIn() {
        TraceSummary summary = TraceSummary.of(
                List.of(new SpanWithService("idp-auth-service", AUDIT), new SpanWithService("idp-auth-service", AUTH)));

        assertThat(summary.rootSpanFound()).isFalse();
        assertThat(summary.rootSpanName()).isEqualTo("authenticate");
        assertThat(summary.rootServiceName()).isEqualTo("idp-auth-service");
        assertThat(summary.start()).isEqualTo(START.plusMillis(10));
    }

    @Test
    @DisplayName("of several spans without a parent, the earliest is the root")
    void given_severalParentlessSpans_when_summarised_then_earliestIsRoot() {
        Span lateOrphan = aSpan().traceId(ROOT.traceId())
                .spanId("0000000000000001")
                .name("late")
                .start(START.plusSeconds(1))
                .build();

        TraceSummary summary = TraceSummary.of(
                List.of(new SpanWithService("other", lateOrphan), new SpanWithService("idp-gateway", ROOT)));

        assertThat(summary.rootSpanName()).isEqualTo("POST /login");
    }

    @Test
    @DisplayName("between roots starting at the same time, the smaller unsigned span id wins")
    void given_rootsStartingTogether_when_summarised_then_smallerUnsignedSpanIdWins() {
        Span high = aSpan().spanId("ffffffffffffffff").name("high").start(START).build();
        Span low = aSpan().spanId("0000000000000002").name("low").start(START).build();

        assertThat(TraceSummary.of(List.of(new SpanWithService("a", high), new SpanWithService("b", low)))
                        .rootSpanName())
                .isEqualTo("low");
    }

    @Test
    @DisplayName("rejects no spans and spans of several traces")
    void given_noSpansOrMixedTraces_when_summarised_then_invalidTraceSummary() {
        Span otherTrace = aSpan().traceId(DomainIds.traceId("4bf92f3577b34da6a3ce929d0e0e4736"))
                .build();

        assertViolation(ViolationCode.INVALID_TRACE_SUMMARY, () -> TraceSummary.of(List.of()));
        assertViolation(
                ViolationCode.INVALID_TRACE_SUMMARY,
                () -> TraceSummary.of(List.of(new SpanWithService("a", ROOT), new SpanWithService("b", otherTrace))));
    }

    @Test
    @DisplayName("the service names cannot be changed")
    void given_summary_when_serviceNamesChanged_then_rejected() {
        assertThatThrownBy(() -> TraceSummary.of(TRACE).serviceNames().add("x"))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
