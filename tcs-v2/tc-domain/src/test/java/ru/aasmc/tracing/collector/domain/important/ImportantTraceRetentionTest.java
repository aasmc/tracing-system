package ru.aasmc.tracing.collector.domain.important;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.aasmc.tracing.collector.testmodel.domain.Violations.assertViolation;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.aasmc.tracing.collector.domain.ViolationCode;

class ImportantTraceRetentionTest {

    @Test
    @DisplayName("положительный срок в целых секундах сохраняется и отсчитывается от первого приёма")
    void given_validDuration_when_constructed_then_secondsAndExpiryAvailable() {
        ImportantTraceRetention retention = new ImportantTraceRetention(Duration.ofHours(24));
        Instant firstReceivedAt = Instant.parse("2026-12-05T10:15:30Z");

        assertThat(retention.toSeconds()).isEqualTo(86_400);
        assertThat(retention.expiresAt(firstReceivedAt)).isEqualTo(Instant.parse("2026-12-06T10:15:30Z"));
    }

    @Test
    @DisplayName("ровно триста шестьдесят пять суток допустимы")
    void given_maximum_when_constructed_then_accepted() {
        assertThat(new ImportantTraceRetention(ImportantTraceRetention.MAX).duration())
                .isEqualTo(Duration.ofDays(365));
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    @DisplayName("отклоняет нулевой и отрицательный срок")
    void given_zeroOrNegative_when_constructed_then_invalidRetention(long seconds) {
        assertViolation(
                ViolationCode.INVALID_IMPORTANT_TRACE_RETENTION,
                () -> new ImportantTraceRetention(Duration.ofSeconds(seconds)));
    }

    @Test
    @DisplayName("отклоняет срок больше максимума и доли секунды")
    void given_tooLargeOrFractional_when_constructed_then_invalidRetention() {
        assertViolation(
                ViolationCode.INVALID_IMPORTANT_TRACE_RETENTION,
                () -> new ImportantTraceRetention(ImportantTraceRetention.MAX.plusSeconds(1)));
        assertViolation(
                ViolationCode.INVALID_IMPORTANT_TRACE_RETENTION,
                () -> new ImportantTraceRetention(Duration.ofSeconds(1, 1)));
    }

    @Test
    @DisplayName("длительность и время первого приёма обязательны")
    void given_nullArguments_when_used_then_nullPointerException() {
        assertThatThrownBy(() -> new ImportantTraceRetention(null)).isInstanceOf(NullPointerException.class);
        ImportantTraceRetention retention = new ImportantTraceRetention(Duration.ofDays(1));
        assertThatThrownBy(() -> retention.expiresAt(null)).isInstanceOf(NullPointerException.class);
    }
}
