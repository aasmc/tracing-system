package ru.aasmc.tracing.collector.domain.operation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.aasmc.tracing.collector.testmodel.domain.IdpScenario.CODE_KEY;
import static ru.aasmc.tracing.collector.testmodel.domain.IdpScenario.CODE_VALUE;
import static ru.aasmc.tracing.collector.testmodel.domain.IdpScenario.IDP_LOGIN;
import static ru.aasmc.tracing.collector.testmodel.domain.IdpScenario.SESSION;
import static ru.aasmc.tracing.collector.testmodel.domain.IdpScenario.SESSION_KEY;
import static ru.aasmc.tracing.collector.testmodel.domain.IdpScenario.SESSION_VALUE;
import static ru.aasmc.tracing.collector.testmodel.domain.IdpScenario.T1;
import static ru.aasmc.tracing.collector.testmodel.domain.IdpScenario.T2;
import static ru.aasmc.tracing.collector.testmodel.domain.IdpScenario.T3;
import static ru.aasmc.tracing.collector.testmodel.domain.Violations.assertViolation;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import ru.aasmc.tracing.collector.domain.ViolationCode;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.testmodel.domain.IdpScenario;
import ru.aasmc.tracing.collector.testmodel.domain.InMemoryCorrelationLookup;

class OperationLinkerTest {

    private static final WalkLimits LIMITS = new WalkLimits(200, 8);
    private static final Instant START = Instant.parse("2026-11-28T09:00:00Z");

    static Stream<Arguments> idpStarts() {
        return Stream.of(
                Arguments.of("the session id", new WalkStart.FromValue(SESSION_VALUE)),
                Arguments.of("the authorization code", new WalkStart.FromValue(CODE_VALUE)),
                Arguments.of("the first-factor trace", new WalkStart.FromTrace(T1)),
                Arguments.of("the second-factor trace", new WalkStart.FromTrace(T2)),
                Arguments.of("the token-exchange trace", new WalkStart.FromTrace(T3)));
    }

    @ParameterizedTest(name = "from {0}")
    @MethodSource("idpStarts")
    @DisplayName("finds all three traces of the IdP login from any of its values or traces")
    void given_idpLogin_when_linkedFromAnyStart_then_allThreeTraces(String name, WalkStart start) {
        BusinessOperation operation = linker(IdpScenario.allStored()).link(IDP_LOGIN, start);

        assertThat(operation).isEqualTo(idpLogin(IdpScenario.allStored(), T1, T2, T3));
        assertThat(operation.primaryValues()).containsExactly(SESSION);
        assertThat(operation.truncated()).isFalse();
    }

    @Test
    @DisplayName("the result does not depend on the order in which the lookup returns rows")
    void given_shuffledLookups_when_linked_then_sameOperation() {
        BusinessOperation expected = idpLogin(IdpScenario.allStored(), T1, T2, T3);

        for (long seed = 0; seed < 50; seed++) {
            OperationLinker linker =
                    new OperationLinker(InMemoryCorrelationLookup.shuffled(IdpScenario.allStored(), seed), LIMITS);

            assertThat(linker.link(IDP_LOGIN, new WalkStart.FromValue(SESSION_VALUE)))
                    .as("seed %d", seed)
                    .isEqualTo(expected);
            assertThat(linker.link(IDP_LOGIN, new WalkStart.FromTrace(T3)))
                    .as("seed %d", seed)
                    .isEqualTo(expected);
        }
    }

    @Test
    @DisplayName("while the second-factor trace is not stored yet, each side finds only its own traces")
    void given_t3StoredBeforeT2_when_linked_then_onlyReachableTraces() {
        OperationLinker linker = linker(IdpScenario.t3BeforeT2());

        assertThat(linker.link(IDP_LOGIN, new WalkStart.FromValue(SESSION_VALUE))
                        .traces())
                .containsExactly(T1);
        assertThat(linker.link(IDP_LOGIN, new WalkStart.FromValue(CODE_VALUE)).traces())
                .containsExactly(T3);
        assertThat(linker.link(IDP_LOGIN, new WalkStart.FromTrace(T3)).traces()).containsExactly(T3);
    }

    @Test
    @DisplayName("after the first-factor trace expired, the rest is still linked and keeps the session id")
    void given_t1Expired_when_linkedFromT3_then_t2AndT3WithSessionId() {
        BusinessOperation operation = linker(IdpScenario.t1Expired()).link(IDP_LOGIN, new WalkStart.FromTrace(T3));

        assertThat(operation).isEqualTo(idpLogin(IdpScenario.t1Expired(), T2, T3));
        assertThat(operation.primaryValues()).containsExactly(SESSION);
    }

    @Test
    @DisplayName("follows only the definition's keys, even when other searchable values are shared")
    void given_sharedValuesOfOtherKeys_when_linked_then_notFollowed() {
        BusinessOperationDefinition sessionOnly =
                new BusinessOperationDefinition("idp.session", "", List.of(SESSION_KEY));
        OperationLinker linker = linker(IdpScenario.allStored());

        BusinessOperation fromT3 = linker.link(sessionOnly, new WalkStart.FromTrace(T3));

        assertThat(fromT3.isEmpty()).isTrue();
        assertThat(fromT3.correlations()).isEmpty();
    }

    @Test
    @DisplayName("two definitions never mix, even when they share a key")
    void given_twoDefinitionsSharingAKey_when_linked_then_eachFollowsOnlyItsOwnKeys() {
        BusinessOperationDefinition sessions = new BusinessOperationDefinition("sessions", "", List.of(SESSION_KEY));
        BusinessOperationDefinition codes =
                new BusinessOperationDefinition("codes", "", List.of(CODE_KEY, SESSION_KEY));
        OperationLinker linker = linker(IdpScenario.allStored());

        assertThat(linker.link(sessions, new WalkStart.FromTrace(T2)).traces()).containsExactly(T2, T1);
        assertThat(linker.link(codes, new WalkStart.FromTrace(T3)).traces()).containsExactly(T2, T1, T3);
        assertThat(linker.link(codes, new WalkStart.FromTrace(T3)).primaryValues())
                .containsExactly(IdpScenario.CODE);
    }

    @Test
    @DisplayName("a cycle of shared values ends once every trace is known")
    void given_cycle_when_linked_then_terminatesWithAllTraces() {
        BusinessOperationDefinition definition = new BusinessOperationDefinition("cycle", "", List.of("a", "b"));
        List<Correlation> rows = List.of(
                row(1, "a", "1"),
                row(1, "b", "3"),
                row(2, "a", "1"),
                row(2, "b", "2"),
                row(3, "b", "2"),
                row(3, "b", "3"));

        BusinessOperation operation = linker(rows).link(definition, new WalkStart.FromTrace(traceId(1)));

        assertThat(operation.traces()).containsExactly(traceId(1), traceId(2), traceId(3));
        assertThat(operation.truncated()).isFalse();
    }

    @Test
    @DisplayName("a value shared by too many traces stops at the trace limit and marks the operation truncated")
    void given_hubValue_when_linked_then_truncatedAtMaxTraces() {
        BusinessOperationDefinition definition = new BusinessOperationDefinition("client", "", List.of("client_id"));
        List<Correlation> rows = IntStream.rangeClosed(1, 10)
                .mapToObj(i -> row(i, "client_id", "bookstore"))
                .toList();
        WalkStart fromValue = new WalkStart.FromValue(new KeyValue("client_id", "bookstore"));
        WalkStart fromTrace = new WalkStart.FromTrace(traceId(7));

        for (long seed = 0; seed < 20; seed++) {
            OperationLinker linker =
                    new OperationLinker(InMemoryCorrelationLookup.shuffled(rows, seed), new WalkLimits(3, 8));

            BusinessOperation byValue = linker.link(definition, fromValue);
            BusinessOperation byTrace = linker.link(definition, fromTrace);

            assertThat(byValue.traces()).as("seed %d", seed).containsExactly(traceId(1), traceId(2), traceId(3));
            assertThat(byValue.truncated()).isTrue();
            assertThat(byValue.traces())
                    .allSatisfy(
                            trace -> assertThat(byValue.correlationsOf(trace)).isNotEmpty());
            assertThat(byTrace.traces()).as("seed %d", seed).containsExactly(traceId(1), traceId(2), traceId(7));
            assertThat(byTrace.truncated()).isTrue();
        }
    }

    @Test
    @DisplayName("a chain longer than the round limit stops there and marks the operation truncated")
    void given_longChain_when_linkedWithFewRounds_then_truncatedAtMaxRounds() {
        BusinessOperationDefinition definition = new BusinessOperationDefinition("chain", "", List.of("k"));
        List<Correlation> rows = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            rows.add(row(i, "k", Integer.toString(i)));
            rows.add(row(i, "k", Integer.toString(i + 1)));
        }
        InMemoryCorrelationLookup lookup = new InMemoryCorrelationLookup(rows);

        BusinessOperation twoRounds = new OperationLinker(lookup, new WalkLimits(200, 2))
                .link(definition, new WalkStart.FromTrace(traceId(1)));
        BusinessOperation enoughRounds = new OperationLinker(lookup, new WalkLimits(200, 8))
                .link(definition, new WalkStart.FromTrace(traceId(1)));

        assertThat(twoRounds.traces()).containsExactly(traceId(1), traceId(2), traceId(3));
        assertThat(twoRounds.truncated()).isTrue();
        assertThat(enoughRounds.traces()).hasSize(5);
        assertThat(enoughRounds.truncated()).isFalse();
    }

    @Test
    @DisplayName("the round limit allows the same walk whether it starts from a trace or from a value")
    void given_twoRounds_when_linkedFromTraceOrValue_then_sameOperation() {
        OperationLinker linker =
                new OperationLinker(new InMemoryCorrelationLookup(IdpScenario.allStored()), new WalkLimits(200, 2));
        BusinessOperation expected = idpLogin(IdpScenario.allStored(), T1, T2, T3);

        assertThat(linker.link(IDP_LOGIN, new WalkStart.FromValue(SESSION_VALUE)))
                .isEqualTo(expected);
        assertThat(linker.link(IDP_LOGIN, new WalkStart.FromTrace(T1))).isEqualTo(expected);
    }

    @Test
    @DisplayName("a walk that found everything within the round limit is not truncated")
    void given_singleTraceWithTwoValues_when_linkedWithOneRound_then_notTruncated() {
        BusinessOperationDefinition definition = new BusinessOperationDefinition("pair", "", List.of("a", "b"));
        List<Correlation> rows = List.of(row(1, "a", "1"), row(1, "b", "2"));

        BusinessOperation operation = new OperationLinker(new InMemoryCorrelationLookup(rows), new WalkLimits(200, 1))
                .link(definition, new WalkStart.FromTrace(traceId(1)));

        assertThat(operation.traces()).containsExactly(traceId(1));
        assertThat(operation.truncated()).isFalse();
    }

    @Test
    @DisplayName("rejects a starting value whose key is not one of the definition's keys")
    void given_foreignKey_when_linked_then_keyNotInDefinition() {
        assertViolation(
                ViolationCode.KEY_NOT_IN_DEFINITION,
                () -> linker(IdpScenario.allStored())
                        .link(IDP_LOGIN, new WalkStart.FromValue(new KeyValue("user_id", "u-42"))));
    }

    @Test
    @DisplayName("a trace without values of the definition, or a value no trace has, gives an empty operation")
    void given_nothingToFollow_when_linked_then_emptyOperation() {
        OperationLinker linker = linker(IdpScenario.allStored());

        BusinessOperation unknownTrace = linker.link(IDP_LOGIN, new WalkStart.FromTrace(traceId(99)));
        BusinessOperation unknownValue =
                linker.link(IDP_LOGIN, new WalkStart.FromValue(new KeyValue(SESSION_KEY, "as-000")));

        assertThat(unknownTrace.isEmpty()).isTrue();
        assertThat(unknownTrace.traces()).isEmpty();
        assertThat(unknownTrace.truncated()).isFalse();
        assertThat(unknownValue.isEmpty()).isTrue();
        assertThat(unknownValue.traces()).isEmpty();
    }

    @Test
    @DisplayName("each round asks only about values and traces not seen before")
    void given_idpLogin_when_linked_then_eachLookupOnlyForNewValuesAndTraces() {
        InMemoryCorrelationLookup fromValue = new InMemoryCorrelationLookup(IdpScenario.allStored());
        InMemoryCorrelationLookup fromTrace = new InMemoryCorrelationLookup(IdpScenario.allStored());

        new OperationLinker(fromValue, LIMITS).link(IDP_LOGIN, new WalkStart.FromValue(SESSION_VALUE));
        new OperationLinker(fromTrace, LIMITS).link(IDP_LOGIN, new WalkStart.FromTrace(T1));

        assertThat(fromValue.tracesWithCalls()).containsExactly(Set.of(SESSION_VALUE), Set.of(CODE_VALUE));
        assertThat(fromValue.valuesOfCalls()).containsExactly(Set.of(T1, T2), Set.of(T3));
        assertThat(fromTrace.tracesWithCalls()).containsExactly(Set.of(SESSION_VALUE), Set.of(CODE_VALUE));
        assertThat(fromTrace.valuesOfCalls()).containsExactly(Set.of(T1), Set.of(T2), Set.of(T3));
    }

    @Test
    @DisplayName("a missing definition or start is a programming error and asks the lookup nothing")
    void given_nulls_when_linked_then_nullPointerExceptionBeforeAnyLookup() {
        InMemoryCorrelationLookup lookup = new InMemoryCorrelationLookup(IdpScenario.allStored());
        OperationLinker linker = new OperationLinker(lookup, LIMITS);

        assertThatThrownBy(() -> linker.link(null, new WalkStart.FromTrace(T1)))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> linker.link(IDP_LOGIN, null)).isInstanceOf(NullPointerException.class);
        assertThat(lookup.valuesOfCalls()).isEmpty();
    }

    private static OperationLinker linker(List<Correlation> rows) {
        return new OperationLinker(new InMemoryCorrelationLookup(rows), LIMITS);
    }

    /** The IdP login operation over the given traces, with the rows of the definition's keys. */
    private static BusinessOperation idpLogin(List<Correlation> rows, TraceId... traces) {
        List<Correlation> linking = rows.stream()
                .filter(correlation -> IDP_LOGIN.hasKey(correlation.key()))
                .toList();
        return new BusinessOperation(IDP_LOGIN, new TreeSet<>(List.of(traces)), linking, false);
    }

    private static TraceId traceId(int number) {
        return new TraceId(0, number);
    }

    private static Correlation row(int trace, String key, String value) {
        return new Correlation(traceId(trace), new SpanId(trace), key, value, START.plusSeconds(trace));
    }
}
