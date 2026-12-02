package ru.aasmc.tracing.collector.domain.retention;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.aasmc.tracing.collector.testmodel.domain.Violations.assertViolation;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import ru.aasmc.tracing.collector.domain.ViolationCode;

class RetentionWindowTest {

    private static final Duration WINDOW = Duration.ofHours(1);
    private static final Duration WIDTH = Duration.ofMinutes(10);
    private static final Duration AHEAD = Duration.ofMinutes(30);
    private static final Duration GRACE = Duration.ofMinutes(1);
    private static final Duration TOLERANCE = Duration.ofMinutes(5);

    private static final RetentionWindow DEFAULTS = new RetentionWindow(WINDOW, WIDTH, AHEAD, GRACE, TOLERANCE);
    private static final Instant NOW = Instant.parse("2026-11-28T10:47:00Z");

    @Test
    @DisplayName("the expiry boundary is the start of the partition containing now minus the window")
    void given_now_when_expiryBoundary_then_startOfPartitionOfNowMinusWindow() {
        assertThat(DEFAULTS.expiryBoundary(NOW)).isEqualTo(Instant.parse("2026-11-28T09:40:00Z"));
        assertThat(DEFAULTS.expiryBoundary(Instant.parse("2026-11-28T10:40:00Z")))
                .isEqualTo(Instant.parse("2026-11-28T09:40:00Z"));
        assertThat(DEFAULTS.expiryBoundary(Instant.parse("2026-11-28T10:39:59.999999999Z")))
                .isEqualTo(Instant.parse("2026-11-28T09:30:00Z"));
    }

    @Test
    @DisplayName("partition bounds count from 2000-01-01T00:00Z, also for widths that do not divide an hour")
    void given_widthNotDividingAnHour_when_expiryBoundary_then_alignedToGridOrigin() {
        Duration width = Duration.ofMinutes(7);
        RetentionWindow window = new RetentionWindow(WINDOW, width, AHEAD, GRACE, TOLERANCE);
        Instant gridPoint = RetentionWindow.GRID_ORIGIN.plus(width.multipliedBy(1_000_000));

        assertThat(window.expiryBoundary(gridPoint.plus(WINDOW).plusSeconds(200)))
                .isEqualTo(gridPoint);
    }

    @Test
    @DisplayName("records received before the expiry boundary are expired; from the boundary on they are kept")
    void given_receivedTimes_when_isExpired_then_beforeBoundaryOnly() {
        Instant boundary = DEFAULTS.expiryBoundary(NOW);

        assertThat(DEFAULTS.isExpired(boundary.minusNanos(1), NOW)).isTrue();
        assertThat(DEFAULTS.isExpired(boundary, NOW)).isFalse();
        assertThat(DEFAULTS.isExpired(NOW, NOW)).isFalse();
    }

    @Test
    @DisplayName("a received time up to the tolerance after now is accepted; later is too far in the future")
    void given_futureReceivedTimes_when_isTooFarInFuture_then_beyondToleranceOnly() {
        assertThat(DEFAULTS.isTooFarInFuture(NOW.plus(TOLERANCE), NOW)).isFalse();
        assertThat(DEFAULTS.isTooFarInFuture(NOW.plus(TOLERANCE).plusNanos(1), NOW))
                .isTrue();
    }

    @Test
    @DisplayName("partitions may be dropped once they ended window plus grace ago, but never after the expiry boundary")
    void given_now_when_dropBoundary_then_windowPlusGraceAgoCappedAtExpiryBoundary() {
        RetentionWindow longGrace = new RetentionWindow(WINDOW, WIDTH, AHEAD, Duration.ofMinutes(15), TOLERANCE);

        assertThat(DEFAULTS.dropBoundary(NOW)).isEqualTo(Instant.parse("2026-11-28T09:40:00Z"));
        assertThat(longGrace.dropBoundary(NOW)).isEqualTo(Instant.parse("2026-11-28T09:32:00Z"));
    }

    @Test
    @DisplayName("partitions must exist up to now plus the configured lead")
    void given_now_when_coverUntil_then_nowPlusAhead() {
        assertThat(DEFAULTS.coverUntil(NOW)).isEqualTo(Instant.parse("2026-11-28T11:17:00Z"));
    }

    @Test
    @DisplayName("for any now and configuration, every droppable partition ends at or before the expiry boundary")
    void given_manyNowsAndConfigurations_when_droppablePartitionCompared_then_notAfterExpiryBoundary() {
        Random random = new Random(20261128);
        List<Duration> widths = List.of(
                Duration.ofSeconds(1),
                Duration.ofMinutes(1),
                Duration.ofMinutes(7),
                Duration.ofMinutes(10),
                Duration.ofMinutes(15),
                Duration.ofHours(1));
        for (int i = 0; i < 10_000; i++) {
            Duration width = widths.get(random.nextInt(widths.size()));
            Duration window = width.multipliedBy(1 + random.nextInt(12)).plusSeconds(random.nextInt(600));
            Duration grace = Duration.ofSeconds(random.nextInt(600));
            RetentionWindow retention = new RetentionWindow(window, width, AHEAD, grace, TOLERANCE);
            Instant now = NOW.plusNanos(random.nextLong(Duration.ofDays(365).toNanos()));

            Instant dropBoundary = retention.dropBoundary(now);
            Instant expiryBoundary = retention.expiryBoundary(now);

            assertThat(dropBoundary)
                    .as("width %s, window %s, grace %s, now %s", width, window, grace, now)
                    .isBeforeOrEqualTo(expiryBoundary);
            assertThat(expiryBoundary).isEqualTo(gridFloor(now.minus(window), width));
            // partitions created with an earlier width end at that width's grid points, off the current grid
            for (Duration earlierWidth : widths) {
                assertThat(gridFloor(dropBoundary, earlierWidth))
                        .as(
                                "earlier width %s, width %s, window %s, grace %s, now %s",
                                earlierWidth, width, window, grace, now)
                        .isBeforeOrEqualTo(expiryBoundary);
            }
        }
    }

    @Test
    @DisplayName("a partition created with an earlier width is not dropped while it still accepts records")
    void given_partitionOfEarlierWidth_when_dropBoundary_then_notDroppableWhileAccepting() {
        Instant partitionEnd = Instant.parse("2026-11-28T09:43:00Z");
        Instant receivedInIt = Instant.parse("2026-11-28T09:41:00Z");

        assertThat(DEFAULTS.isExpired(receivedInIt, NOW)).isFalse();
        assertThat(partitionEnd).isAfter(DEFAULTS.dropBoundary(NOW));
    }

    @Test
    @DisplayName("before the grid origin, bounds are floored, not rounded towards the origin")
    void given_nowBeforeGridOrigin_when_expiryBoundary_then_floored() {
        assertThat(DEFAULTS.expiryBoundary(Instant.parse("1999-12-31T23:55:00Z")))
                .isEqualTo(Instant.parse("1999-12-31T22:50:00Z"));
    }

    @Test
    @DisplayName("a zero drop grace is allowed")
    void given_zeroGrace_when_constructed_then_accepted() {
        RetentionWindow window = new RetentionWindow(WINDOW, WIDTH, AHEAD, Duration.ZERO, TOLERANCE);
        Instant onGrid = Instant.parse("2026-11-28T10:40:00Z");

        assertThat(window.dropBoundary(onGrid)).isEqualTo(onGrid.minus(WINDOW));
    }

    static Stream<Arguments> invalidConfigurations() {
        Duration zero = Duration.ZERO;
        Duration negative = Duration.ofSeconds(-1);
        return Stream.of(
                Arguments.of("window zero", new Duration[] {zero, WIDTH, AHEAD, GRACE, TOLERANCE}),
                Arguments.of("width zero", new Duration[] {WINDOW, zero, AHEAD, GRACE, TOLERANCE}),
                Arguments.of("width negative", new Duration[] {WINDOW, negative, AHEAD, GRACE, TOLERANCE}),
                Arguments.of("ahead zero", new Duration[] {WINDOW, WIDTH, zero, GRACE, TOLERANCE}),
                Arguments.of("grace negative", new Duration[] {WINDOW, WIDTH, AHEAD, negative, TOLERANCE}),
                Arguments.of("tolerance zero", new Duration[] {WINDOW, WIDTH, AHEAD, GRACE, zero}),
                Arguments.of("tolerance equal to ahead", new Duration[] {WINDOW, WIDTH, AHEAD, GRACE, AHEAD}),
                Arguments.of(
                        "tolerance beyond ahead", new Duration[] {WINDOW, WIDTH, AHEAD, GRACE, AHEAD.plusSeconds(1)}),
                Arguments.of(
                        "width not whole microseconds",
                        new Duration[] {WINDOW, Duration.ofNanos(600_000_000_500L), AHEAD, GRACE, TOLERANCE}),
                Arguments.of(
                        "window shorter than width",
                        new Duration[] {WIDTH.minusSeconds(1), WIDTH, AHEAD, GRACE, TOLERANCE}));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidConfigurations")
    @DisplayName("rejects invalid configurations")
    void given_invalidConfiguration_when_constructed_then_invalidRetentionWindow(String name, Duration[] values) {
        assertViolation(
                ViolationCode.INVALID_RETENTION_WINDOW,
                () -> new RetentionWindow(values[0], values[1], values[2], values[3], values[4]));
    }

    @Test
    @DisplayName("rejects a missing duration")
    void given_nullDuration_when_constructed_then_rejected() {
        assertThatThrownBy(() -> new RetentionWindow(WINDOW, null, AHEAD, GRACE, TOLERANCE))
                .isInstanceOf(NullPointerException.class);
    }

    /** The latest multiple of {@code width} after the grid origin that is not after {@code instant}. */
    private static Instant gridFloor(Instant instant, Duration width) {
        long seconds = Duration.between(RetentionWindow.GRID_ORIGIN, instant).toSeconds();
        long widthSeconds = width.toSeconds();
        return RetentionWindow.GRID_ORIGIN.plusSeconds(Math.floorDiv(seconds, widthSeconds) * widthSeconds);
    }
}
