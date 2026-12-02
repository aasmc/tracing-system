package ru.aasmc.tracing.collector.domain.retention;

import static ru.aasmc.tracing.collector.domain.DomainViolationException.require;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import ru.aasmc.tracing.collector.domain.ViolationCode;

/**
 * How long received records are kept, and how the time-partitioned storage behind them is created and dropped.
 *
 * <p>Records are placed by their received time into partitions of {@code partitionWidth}. Partition bounds are
 * multiples of the width counted from {@link #GRID_ORIGIN}. A record is kept for at least {@code window}: it is
 * accepted while its partition is not older than {@code window}, and a partition is dropped only once it ended at least
 * {@code window + dropGrace} ago and not after the {@linkplain #expiryBoundary expiry boundary}. So no accepted record
 * is ever written into a partition that may be dropped at the same time, even into a partition created with an earlier
 * width.
 *
 * <p>Rules ({@code INVALID_RETENTION_WINDOW}): all durations positive except {@code dropGrace}, which may be zero;
 * {@code partitionWidth} a whole number of microseconds, the resolution of the database's timestamps;
 * {@code window ≥ partitionWidth}; {@code futureTolerance < partitionsAhead}, so a record accepted as not too far in
 * the future always has a partition.
 *
 * @param window how long records are kept, counted from their received time
 * @param partitionWidth the time span of one partition
 * @param partitionsAhead how far partitions are created ahead of now
 * @param dropGrace how much longer than {@code window} a partition is kept before it is dropped
 * @param futureTolerance how far in the future a received time may be; a producer clock running ahead by more than
 *     this is not accepted
 */
public record RetentionWindow(
        Duration window,
        Duration partitionWidth,
        Duration partitionsAhead,
        Duration dropGrace,
        Duration futureTolerance) {

    /** The instant partition bounds are counted from; the database aligns its partitions to the same origin. */
    public static final Instant GRID_ORIGIN = Instant.parse("2000-01-01T00:00:00Z");

    public RetentionWindow {
        Objects.requireNonNull(window, "window");
        Objects.requireNonNull(partitionWidth, "partitionWidth");
        Objects.requireNonNull(partitionsAhead, "partitionsAhead");
        Objects.requireNonNull(dropGrace, "dropGrace");
        Objects.requireNonNull(futureTolerance, "futureTolerance");
        require(
                window.isPositive()
                        && partitionWidth.isPositive()
                        && partitionsAhead.isPositive()
                        && !dropGrace.isNegative()
                        && futureTolerance.isPositive(),
                ViolationCode.INVALID_RETENTION_WINDOW,
                "durations must be positive (the drop grace may be zero)");
        require(
                partitionWidth.toNanosPart() % 1_000 == 0,
                ViolationCode.INVALID_RETENTION_WINDOW,
                "partition width " + partitionWidth + " is not a whole number of microseconds");
        require(
                window.compareTo(partitionWidth) >= 0,
                ViolationCode.INVALID_RETENTION_WINDOW,
                "window " + window + " is shorter than the partition width " + partitionWidth);
        require(
                futureTolerance.compareTo(partitionsAhead) < 0,
                ViolationCode.INVALID_RETENTION_WINDOW,
                "future tolerance " + futureTolerance + " is not shorter than partitions ahead " + partitionsAhead);
    }

    /**
     * Start of the partition that contains {@code now − window}. Records received before it are not accepted.
     *
     * <p>Partition bounds are the points {@code GRID_ORIGIN + k · partitionWidth} (the same grid the database's
     * {@code date_bin} aligns partitions to), so the computation counts widths from {@link #GRID_ORIGIN}: the number of
     * whole widths between the origin and {@code now − window} is the index of the partition containing it, and the
     * bound is that index converted back to an instant.
     *
     * <p>{@code Duration.dividedBy} truncates towards zero, which equals floor only for non-negative values. For an
     * instant before the grid origin the quotient is negative, and truncation would round it up to the next bound
     * instead of down. So when the duration is negative and the division was not exact (multiplying the quotient back
     * does not give the duration), the index is decremented by one.
     *
     * <p>Example: origin 2000-01-01, window 1 h, width 10 min, {@code now} = 2026-11-28T10:47Z. Then
     * {@code now − window} = 09:47, which lies in the partition [09:40, 09:50), and the result is 09:40.
     */
    public Instant expiryBoundary(Instant now) {
        Duration sinceOrigin = Duration.between(GRID_ORIGIN, now.minus(window));
        long widths = sinceOrigin.dividedBy(partitionWidth);
        if (sinceOrigin.isNegative() && !partitionWidth.multipliedBy(widths).equals(sinceOrigin)) {
            widths--;
        }
        return GRID_ORIGIN.plus(partitionWidth.multipliedBy(widths));
    }

    /** Whether a record received at {@code receivedAt} is too old to be accepted. */
    public boolean isExpired(Instant receivedAt, Instant now) {
        return receivedAt.isBefore(expiryBoundary(now));
    }

    /** Whether {@code receivedAt} lies more than {@code futureTolerance} after {@code now}. */
    public boolean isTooFarInFuture(Instant receivedAt, Instant now) {
        return receivedAt.isAfter(now.plus(futureTolerance));
    }

    /**
     * Partitions ending at or before this instant may be dropped: {@code now − window − dropGrace}, or the
     * {@linkplain #expiryBoundary expiry boundary} if that is earlier. The cap matters for partitions created with an
     * earlier width: their ends need not fall on the current width's grid, so {@code now − window − dropGrace} alone
     * could allow dropping a partition that still accepts records.
     */
    public Instant dropBoundary(Instant now) {
        Instant windowAndGraceAgo = now.minus(window).minus(dropGrace);
        Instant expiryBoundary = expiryBoundary(now);
        return windowAndGraceAgo.isBefore(expiryBoundary) ? windowAndGraceAgo : expiryBoundary;
    }

    /** Partitions must exist up to this instant: {@code now + partitionsAhead}. */
    public Instant coverUntil(Instant now) {
        return now.plus(partitionsAhead);
    }
}
