package ru.aasmc.tracing.collector.domain.retention;

import static ru.aasmc.tracing.collector.domain.DomainViolationException.require;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import ru.aasmc.tracing.collector.domain.ViolationCode;

/**
 * Как долго хранятся полученные записи и как создаются и удаляются опирающиеся на них секционированные по времени
 * хранилища.
 *
 * <p>Записи по времени получения размещаются в секциях шириной {@code partitionWidth}. Границы секций — кратные
 * ширине значения, отсчитываемые от {@link #GRID_ORIGIN}. Запись хранится как минимум {@code window}: она
 * принимается, пока её секция не старше {@code window}, а секция удаляется, только когда она завершилась не менее
 * чем {@code window + dropGrace} назад и не позднее {@linkplain #expiryBoundary границы истечения}. Поэтому ни одна
 * принятая запись никогда не попадает в секцию, которая может быть удалена одновременно с записью, даже в секцию,
 * созданную с прежней шириной.
 *
 * <p>Правила ({@code INVALID_RETENTION_WINDOW}): все длительности положительные, кроме {@code dropGrace}, которая
 * может быть нулевой; {@code partitionWidth} — целое число микросекунд, разрешение меток времени базы данных;
 * {@code window ≥ partitionWidth}; {@code futureTolerance < partitionsAhead}, чтобы запись, принятая как не слишком
 * далёкая в будущем, всегда имела секцию.
 *
 * @param window как долго хранятся записи, отсчёт от времени их получения
 * @param partitionWidth временной диапазон одной секции
 * @param partitionsAhead насколько далеко вперёд от текущего момента создаются секции
 * @param dropGrace насколько дольше {@code window} секция хранится до удаления
 * @param futureTolerance насколько далеко в будущем может лежать время получения; часы производителя,
 *     опережающие больше чем на это значение, не принимаются
 */
public record RetentionWindow(
        Duration window,
        Duration partitionWidth,
        Duration partitionsAhead,
        Duration dropGrace,
        Duration futureTolerance) {

    /** Момент времени, от которого отсчитываются границы секций; база данных выравнивает свои секции по тому же началу. */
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
     * Начало секции, содержащей {@code now − window}. Записи, полученные раньше этого момента, не принимаются.
     *
     * <p>Границы секций — точки {@code GRID_ORIGIN + k · partitionWidth} (та же сетка, по которой {@code date_bin}
     * базы данных выравнивает секции), поэтому вычисление отсчитывает ширины от {@link #GRID_ORIGIN}: число целых
     * ширин между началом сетки и {@code now − window} — это индекс содержащей её секции, а граница — этот индекс,
     * переведённый обратно в момент времени.
     *
     * <p>{@code Duration.dividedBy} усекает к нулю, что равно округлению вниз только для неотрицательных значений.
     * Для момента раньше начала сетки частное отрицательно, и усечение округлило бы его к следующей границе вверх
     * вместо округления вниз. Поэтому, когда длительность отрицательна и деление не было точным (умножение частного
     * обратно не даёт исходную длительность), индекс уменьшается на один.
     *
     * <p>Пример: начало сетки 2000-01-01, window 1 ч, ширина 10 мин, {@code now} = 2026-11-28T10:47Z. Тогда
     * {@code now − window} = 09:47, что лежит в секции [09:40, 09:50), и результат — 09:40.
     */
    public Instant expiryBoundary(Instant now) {
        Duration sinceOrigin = Duration.between(GRID_ORIGIN, now.minus(window));
        long widths = sinceOrigin.dividedBy(partitionWidth);
        if (sinceOrigin.isNegative() && !partitionWidth.multipliedBy(widths).equals(sinceOrigin)) {
            widths--;
        }
        return GRID_ORIGIN.plus(partitionWidth.multipliedBy(widths));
    }

    /** Является ли запись, полученная в момент {@code receivedAt}, слишком старой для принятия. */
    public boolean isExpired(Instant receivedAt, Instant now) {
        return receivedAt.isBefore(expiryBoundary(now));
    }

    /** Лежит ли {@code receivedAt} более чем на {@code futureTolerance} позже {@code now}. */
    public boolean isTooFarInFuture(Instant receivedAt, Instant now) {
        return receivedAt.isAfter(now.plus(futureTolerance));
    }

    /**
     * Секции, завершившиеся не позднее этого момента, могут быть удалены: {@code now − window − dropGrace} или
     * {@linkplain #expiryBoundary граница истечения}, если она раньше. Ограничение важно для секций, созданных с
     * прежней шириной: их концы не обязаны попадать на сетку текущей ширины, поэтому одного
     * {@code now − window − dropGrace} могло бы быть достаточно для удаления секции, которая ещё принимает записи.
     */
    public Instant dropBoundary(Instant now) {
        Instant windowAndGraceAgo = now.minus(window).minus(dropGrace);
        Instant expiryBoundary = expiryBoundary(now);
        return windowAndGraceAgo.isBefore(expiryBoundary) ? windowAndGraceAgo : expiryBoundary;
    }

    /** Секции должны существовать до этого момента: {@code now + partitionsAhead}. */
    public Instant coverUntil(Instant now) {
        return now.plus(partitionsAhead);
    }
}
