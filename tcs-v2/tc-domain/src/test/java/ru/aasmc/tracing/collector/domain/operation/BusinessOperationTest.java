package ru.aasmc.tracing.collector.domain.operation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.aasmc.tracing.collector.testmodel.domain.IdpScenario.CODE;
import static ru.aasmc.tracing.collector.testmodel.domain.IdpScenario.IDP_LOGIN;
import static ru.aasmc.tracing.collector.testmodel.domain.IdpScenario.SESSION;
import static ru.aasmc.tracing.collector.testmodel.domain.IdpScenario.T1;
import static ru.aasmc.tracing.collector.testmodel.domain.IdpScenario.T2;
import static ru.aasmc.tracing.collector.testmodel.domain.IdpScenario.T3;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.testmodel.domain.IdpScenario;
import ru.aasmc.tracing.collector.testmodel.domain.Permutations;

class BusinessOperationTest {

    private static final List<Correlation> LINKING = IdpScenario.allStored().stream()
            .filter(correlation -> IDP_LOGIN.hasKey(correlation.key()))
            .toList();

    @Test
    @DisplayName("операции с одинаковыми трейсами и корреляциями равны при любом порядке входа")
    void given_anyInputOrder_when_constructed_then_equal() {
        BusinessOperation expected =
                new BusinessOperation(IDP_LOGIN, new TreeSet<>(Set.of(T1, T2, T3)), LINKING, false);

        assertThat(Permutations.allOrders(LINKING))
                .allSatisfy(order -> assertThat(
                                new BusinessOperation(IDP_LOGIN, new TreeSet<>(Set.of(T3, T1, T2)), order, false))
                        .isEqualTo(expected));
    }

    @Test
    @DisplayName(
            "трейсы отсортированы по идентификатору; корреляции — по трейсу, началу спана, спану, ключу и значению")
    void given_operation_when_read_then_sorted() {
        Instant sameStart = Instant.parse("2026-11-28T09:15:02Z");
        Correlation later = new Correlation(T1, IdpScenario.T1_SPAN, "b", "1", sameStart.plusSeconds(1));
        Correlation keyB = new Correlation(T1, IdpScenario.T1_SPAN, "b", "1", sameStart);
        Correlation keyA = new Correlation(T1, IdpScenario.T1_SPAN, "a", "2", sameStart);
        Correlation valueOne = new Correlation(T1, IdpScenario.T1_SPAN, "a", "1", sameStart);
        Correlation otherSpan = new Correlation(T1, new SpanId(-1), "a", "1", sameStart);
        Correlation otherTrace = new Correlation(T2, IdpScenario.T2_SPAN, "a", "1", sameStart);
        SortedSet<TraceId> descending = new TreeSet<>(Comparator.reverseOrder());
        descending.addAll(List.of(T1, T2));

        BusinessOperation operation = new BusinessOperation(
                IDP_LOGIN, descending, List.of(later, otherSpan, otherTrace, keyB, keyA, valueOne), false);

        assertThat(operation.traces()).containsExactly(T2, T1);
        assertThat(operation.correlations()).containsExactly(otherTrace, valueOne, keyA, keyB, otherSpan, later);
    }

    @Test
    @DisplayName("первичные значения — различные значения первичного ключа")
    void given_operation_when_primaryValues_then_distinctPrimaryKeyValues() {
        BusinessOperation operation =
                new BusinessOperation(IDP_LOGIN, new TreeSet<>(Set.of(T1, T2, T3)), LINKING, false);

        assertThat(operation.primaryValues()).containsExactly(SESSION);
    }

    @Test
    @DisplayName("перечисляет корреляции одного трейса")
    void given_operation_when_correlationsOf_then_onlyThatTrace() {
        BusinessOperation operation =
                new BusinessOperation(IDP_LOGIN, new TreeSet<>(Set.of(T1, T2, T3)), LINKING, false);

        assertThat(operation.correlationsOf(T2)).extracting(Correlation::value).containsExactly(SESSION, CODE);
        assertThat(operation.correlationsOf(T3)).extracting(Correlation::value).containsExactly(CODE);
    }

    @Test
    @DisplayName("операция без корреляций пуста")
    void given_noCorrelations_when_isEmpty_then_true() {
        assertThat(new BusinessOperation(IDP_LOGIN, new TreeSet<>(Set.of(T1)), List.of(), false).isEmpty())
                .isTrue();
        assertThat(new BusinessOperation(IDP_LOGIN, new TreeSet<>(Set.of(T1, T2, T3)), LINKING, false).isEmpty())
                .isFalse();
    }

    @Test
    @DisplayName("трейсы и корреляции изменить нельзя")
    void given_operation_when_collectionsChanged_then_rejected() {
        BusinessOperation operation = new BusinessOperation(IDP_LOGIN, new TreeSet<>(Set.of(T1)), LINKING, false);

        assertThatThrownBy(() -> operation.traces().add(T2)).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> operation.correlations().clear()).isInstanceOf(UnsupportedOperationException.class);
    }
}
