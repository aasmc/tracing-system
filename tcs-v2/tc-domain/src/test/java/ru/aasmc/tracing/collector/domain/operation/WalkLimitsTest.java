package ru.aasmc.tracing.collector.domain.operation;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.domain.Violations.assertViolation;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.aasmc.tracing.collector.domain.ViolationCode;

class WalkLimitsTest {

    @Test
    @DisplayName("limits of one are allowed")
    void given_ones_when_constructed_then_accepted() {
        assertThat(new WalkLimits(1, 1)).isEqualTo(new WalkLimits(1, 1));
    }

    @Test
    @DisplayName("rejects limits below one")
    void given_nonPositiveLimits_when_constructed_then_invalidWalkLimits() {
        assertViolation(ViolationCode.INVALID_WALK_LIMITS, () -> new WalkLimits(0, 8));
        assertViolation(ViolationCode.INVALID_WALK_LIMITS, () -> new WalkLimits(200, 0));
        assertViolation(ViolationCode.INVALID_WALK_LIMITS, () -> new WalkLimits(-1, -1));
    }

    @Test
    @DisplayName("rejects the largest int as the trace limit, because one trace more than the limit is looked up")
    void given_maxIntTraces_when_constructed_then_invalidWalkLimits() {
        assertViolation(ViolationCode.INVALID_WALK_LIMITS, () -> new WalkLimits(Integer.MAX_VALUE, 8));
        assertThat(new WalkLimits(Integer.MAX_VALUE - 1, 8).maxTraces()).isEqualTo(Integer.MAX_VALUE - 1);
    }
}
