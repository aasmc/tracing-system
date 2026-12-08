package ru.aasmc.tracing.collector.opensearch.schema;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoField;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Формирует и строго разбирает имена обычных индексов, привязанных к настроенным интервалам UTC (по умолчанию
 * десять минут). Конкретный
 * временной bucket нужен, чтобы читать диапазон через alias и позднее удалять истёкшие данные целым индексом,
 * а не отдельными документами. Это разбиение по времени не является шардированием: число primary shards и
 * маршрутизация документов внутри каждого индекса задаются независимо и не меняются при переходе к новому bucket.
 *
 * <p>Phase 1 создаёт только текущий и следующий buckets, чтобы запись не зависела от близкой границы интервала.
 * Создание более далёких buckets и удаление истёкших выполняет retention maintenance в Phase 2.
 * Формат суффикса всегда {@code yyyyMMddtHHmmssz}; часовой пояс JVM и календарные переходы на другое время не
 * участвуют в вычислениях.
 */
public final class IndexNames {

    /** Фиксированная длительность временного bucket, общая для вычисления имени и обеих границ. */
    public static final Duration BUCKET_DURATION = Duration.ofMinutes(10);

    private static final Pattern PREFIX = Pattern.compile("[a-z][a-z0-9-]*-v[1-9][0-9]*-");
    private static final DateTimeFormatter TIMESTAMP = new DateTimeFormatterBuilder()
            .appendValue(ChronoField.YEAR, 4)
            .appendValue(ChronoField.MONTH_OF_YEAR, 2)
            .appendValue(ChronoField.DAY_OF_MONTH, 2)
            .appendLiteral('t')
            .appendValue(ChronoField.HOUR_OF_DAY, 2)
            .appendValue(ChronoField.MINUTE_OF_HOUR, 2)
            .appendValue(ChronoField.SECOND_OF_MINUTE, 2)
            .appendLiteral('z')
            .toFormatter(Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT)
            .withZone(ZoneOffset.UTC);

    private IndexNames() {}

    /**
     * Округляет момент вниз до границы стандартной десятиминутной сетки и возвращает канонический bucket.
     * Вычитание остатка через {@code floorMod} корректно и для времени до Unix epoch, когда обычный остаток мог бы
     * быть отрицательным. Наносекунды не попадают в имя, но влияют на выбор bucket только через фактический момент.
     *
     * @param prefix версионированный префикс, заканчивающийся дефисом, например {@code tc-span-v1-}
     * @param instant момент, для которого выбирается bucket; интерпретируется как точка на шкале UTC
     * @return каноническое имя и границы {@code [lowerBound, upperBound)}
     * @throws IllegalArgumentException если префикс не соответствует версионированному формату
     * @throws NullPointerException если {@code instant} равен {@code null}
     */
    public static Bucket bucket(String prefix, Instant instant) {
        return bucket(prefix, instant, BUCKET_DURATION);
    }

    /** Выбирает bucket на сетке UTC с явно заданной положительной шириной в целых секундах. */
    public static Bucket bucket(String prefix, Instant instant, Duration duration) {
        validatePrefix(prefix);
        Objects.requireNonNull(instant, "instant");
        long bucketSeconds = validateDuration(duration);
        long epochSecond = instant.getEpochSecond();
        Instant lowerBound = Instant.ofEpochSecond(epochSecond - Math.floorMod(epochSecond, bucketSeconds));
        return new Bucket(prefix + TIMESTAMP.format(lowerBound), lowerBound, lowerBound.plus(duration));
    }

    /**
     * Разбирает имя и восстанавливает границы только после канонической проверки. Повторное форматирование нижней
     * границы отклоняет uppercase, неправильную минуту, дополнительные суффиксы и другие имена, которые формально
     * могли бы быть приняты шаблоном index, но не обозначают bucket выбранной сетки. Несуществующая календарная дата
     * отклоняется строгим parser.
     *
     * @param prefix ожидаемый версионированный префикс; имя другого семейства отклоняется
     * @param name полное имя concrete index, включая lowercase UTC-суффикс
     * @return то же каноническое имя и вычисленный полуинтервал {@code [lowerBound, upperBound)}
     * @throws IllegalArgumentException если префикс или имя неканоничны, дата невозможна либо нижняя граница не
     *                                  принадлежит выбранной сетке
     */
    public static Bucket parseBucket(String prefix, String name) {
        return parseBucket(prefix, name, BUCKET_DURATION);
    }

    /** Разбирает canonical bucket с той же явной шириной, которая использовалась при записи. */
    public static Bucket parseBucket(String prefix, String name, Duration duration) {
        validatePrefix(prefix);
        validateDuration(duration);
        if (name == null || !name.startsWith(prefix)) {
            throw invalidName(name);
        }
        try {
            Instant lowerBound = LocalDateTime.parse(name.substring(prefix.length()), TIMESTAMP)
                    .toInstant(ZoneOffset.UTC);
            Bucket bucket = new Bucket(name, lowerBound, lowerBound.plus(duration));
            Bucket canonical = bucket(prefix, lowerBound, duration);
            if (!bucket.equals(canonical)) {
                throw invalidName(name);
            }
            return bucket;
        } catch (DateTimeException exception) {
            throw new IllegalArgumentException("Invalid OpenSearch bucket name: " + name, exception);
        }
    }

    private static long validateDuration(Duration duration) {
        Objects.requireNonNull(duration, "duration");
        if (duration.isZero() || duration.isNegative() || duration.toNanosPart() != 0) {
            throw new IllegalArgumentException("OpenSearch bucket duration must be a positive whole number of seconds");
        }
        return duration.toSeconds();
    }

    /**
     * Ограничивает префикс безопасным версионированным форматом, чтобы suffix нельзя было подменить произвольным
     * именем индекса или wildcard.
     *
     * @param prefix проверяемый префикс
     * @throws IllegalArgumentException если префикс пуст или не соответствует формату
     */
    private static void validatePrefix(String prefix) {
        if (prefix == null || !PREFIX.matcher(prefix).matches()) {
            throw new IllegalArgumentException("Invalid versioned OpenSearch index prefix: " + prefix);
        }
    }

    private static IllegalArgumentException invalidName(String name) {
        return new IllegalArgumentException("Invalid OpenSearch bucket name: " + name);
    }

    /**
     * Неизменяемое описание concrete index и его временного полуинтервала.
     *
     * @param name каноническое полное имя индекса с версией и UTC-суффиксом
     * @param lowerBound включённая нижняя граница bucket
     * @param upperBound исключённая верхняя граница, следующая отметка выбранной сетки после lowerBound
     */
    public record Bucket(String name, Instant lowerBound, Instant upperBound) {
        /**
         * Запрещает описание bucket с незаполненным именем или границей.
         *
         * @throws NullPointerException если любой компонент равен {@code null}
         */
        public Bucket {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(lowerBound, "lowerBound");
            Objects.requireNonNull(upperBound, "upperBound");
        }
    }
}
