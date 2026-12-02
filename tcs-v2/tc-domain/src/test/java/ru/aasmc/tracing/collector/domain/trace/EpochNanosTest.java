package ru.aasmc.tracing.collector.domain.trace;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.domain.Violations.assertViolation;

import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.aasmc.tracing.collector.domain.ViolationCode;

class EpochNanosTest {

    private static final long NANOS = 1_795_857_302_130_456_789L;

    @Test
    @DisplayName("converts to the exact instant")
    void given_nanos_when_toInstant_then_exact() {
        assertThat(new EpochNanos(NANOS).toInstant()).isEqualTo(Instant.parse("2026-11-28T09:15:02.130456789Z"));
    }

    @Test
    @DisplayName("for storage, cuts the nanoseconds down to whole microseconds instead of rounding")
    void given_nanos_when_toMicrosInstant_then_cutNotRounded() {
        assertThat(new EpochNanos(NANOS).toMicrosInstant()).isEqualTo(Instant.parse("2026-11-28T09:15:02.130456Z"));
    }

    @Test
    @DisplayName("rejects a time before the epoch")
    void given_negative_when_constructed_then_invalidTime() {
        assertViolation(ViolationCode.INVALID_TIME, () -> new EpochNanos(-1));
    }
}
