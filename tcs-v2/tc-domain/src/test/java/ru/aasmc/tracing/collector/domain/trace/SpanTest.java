package ru.aasmc.tracing.collector.domain.trace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aChildOf;
import static ru.aasmc.tracing.collector.testmodel.domain.SpanBuilder.aSpan;
import static ru.aasmc.tracing.collector.testmodel.domain.Violations.assertViolation;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.aasmc.tracing.collector.domain.ViolationCode;
import ru.aasmc.tracing.collector.domain.attribute.Attributes;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;

class SpanTest {

    @Test
    @DisplayName("the duration is end minus start in nanoseconds; a zero duration is allowed")
    void given_startAndEnd_when_durationNanos_then_difference() {
        assertThat(aSpan().duration(Duration.ofNanos(1_500_000_123)).build().durationNanos())
                .isEqualTo(1_500_000_123L);
        assertThat(aSpan().duration(Duration.ZERO).build().durationNanos()).isZero();
    }

    @Test
    @DisplayName("rejects a span that ends before it starts")
    void given_endBeforeStart_when_constructed_then_invalidTime() {
        assertViolation(
                ViolationCode.INVALID_TIME,
                () -> aSpan().duration(Duration.ofNanos(-1)).build());
    }

    @Test
    @DisplayName("rejects a span that is its own parent")
    void given_ownParent_when_constructed_then_invalidSpan() {
        assertViolation(
                ViolationCode.INVALID_SPAN,
                () -> aSpan().spanId("b7ad6b7169203331")
                        .parent(DomainIds.spanId("b7ad6b7169203331"))
                        .build());
    }

    @Test
    @DisplayName("a span without a parent is a root; a child is not")
    void given_rootAndChild_when_isRoot_then_onlyRootIs() {
        Span root = aSpan().build();

        assertThat(root.isRoot()).isTrue();
        assertThat(aChildOf(root, "00f067aa0ba902b7").build().isRoot()).isFalse();
    }

    @Test
    @DisplayName("only status ERROR is an error")
    void given_statuses_when_isError_then_onlyError() {
        assertThat(aSpan().error().build().isError()).isTrue();
        assertThat(aSpan().build().isError()).isFalse();
    }

    @Test
    @DisplayName("events and links are copied, so later changes to the given lists do not show")
    void given_mutableLists_when_constructed_then_copied() {
        Span template = aSpan().build();
        List<SpanEvent> events = new ArrayList<>();
        events.add(new SpanEvent("exception", template.start(), Attributes.empty(), 0));
        List<SpanLink> links = new ArrayList<>();

        Span span = new Span(
                template.traceId(),
                template.spanId(),
                Optional.empty(),
                template.name(),
                template.kind(),
                template.start(),
                template.end(),
                template.status(),
                template.flags(),
                template.traceState(),
                template.attributes(),
                events,
                links,
                template.dropped());
        events.clear();

        assertThat(span.events()).hasSize(1);
        assertThatThrownBy(() -> span.links().add(null)).isInstanceOf(UnsupportedOperationException.class);
    }
}
