package ru.aasmc.tracing.collector.query;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Настройки чтения в {@code tcs.query}: каждый размер, счётчик и таймаут прикладного API. Нечисловые значения
 * проверяются при связывании, поэтому недопустимая настройка роняет старт контекста, а не первый запрос.
 *
 * @param statementTimeout таймаут одного запроса к базе, устанавливаемый на транзакцию; превышение — это
 *     {@link QueryTimeoutException}
 * @param maxSpansPerTrace наибольшее число спанов одного трейса в представлении; более ранние по времени начала
 *     остаются, представление помечается обрезанным
 * @param maxSpanMatches наибольшее число трейсов, возвращаемых при поиске трейсов по идентификатору спана
 * @param maxCriteria наибольшее число различных критериев одного поиска по атрибутам
 * @param defaultPageSize размер страницы поиска, когда клиент не задал свой
 * @param maxPageSize наибольший размер страницы поиска; больший запрошенный размер обрезается с предупреждением
 * @param clockSkewAllowance допуск на расхождение часов продюсеров и брокера: нижняя граница времени приёма
 *     вычисляется как начало поиска минус этот допуск
 * @param attributeKeysCacheTtl как долго кэшируется список ключей атрибутов
 * @param fallbackHealthCacheTtl как долго кэшируется результат проверки здоровья реплики, прежде чем чтения
 *     пойдут на primary
 * @param queryPermits число одновременных коротких OpenSearch read sessions; по умолчанию 4
 * @param aggregationPageSize размер одной composite-страницы criterion stream; по умолчанию 1000
 */
@ConfigurationProperties("tcs.query")
public record QueryProperties(
        Duration statementTimeout,
        int maxSpansPerTrace,
        int maxSpanMatches,
        int maxCriteria,
        int defaultPageSize,
        int maxPageSize,
        Duration clockSkewAllowance,
        Duration attributeKeysCacheTtl,
        Duration fallbackHealthCacheTtl,
        Integer queryPermits,
        Integer aggregationPageSize) {

    public QueryProperties {
        if (queryPermits == null) {
            queryPermits = 4;
        }
        if (aggregationPageSize == null) {
            aggregationPageSize = 1_000;
        }
        requirePositive(statementTimeout, "statementTimeout");
        requireMillisecondResolution(statementTimeout, "statementTimeout");
        requirePositive(clockSkewAllowance, "clockSkewAllowance");
        requirePositive(attributeKeysCacheTtl, "attributeKeysCacheTtl");
        requirePositive(fallbackHealthCacheTtl, "fallbackHealthCacheTtl");
        if (maxSpansPerTrace < 1 || maxSpanMatches < 1 || maxCriteria < 1 || defaultPageSize < 1 || maxPageSize < 1) {
            throw new IllegalArgumentException(
                    "query limits must be positive: max spans per trace " + maxSpansPerTrace + ", max span matches "
                            + maxSpanMatches + ", max criteria " + maxCriteria + ", default page size "
                            + defaultPageSize + ", max page size " + maxPageSize);
        }
        if (defaultPageSize > maxPageSize) {
            throw new IllegalArgumentException(
                    "default page size " + defaultPageSize + " exceeds max page size " + maxPageSize);
        }
        if (queryPermits < 1 || aggregationPageSize < 1) {
            throw new IllegalArgumentException("query permits and aggregation page size must be positive");
        }
        // выборки читают на одну строку больше лимита, поэтому наибольший int переполнил бы limit + 1
        if (maxSpansPerTrace == Integer.MAX_VALUE || maxPageSize == Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    "limits must stay below " + Integer.MAX_VALUE + " so that limit + 1 does not overflow");
        }
    }

    /** PostgreSQL хранит таймауты в миллисекундах: меньшая положительная настройка стала бы нулём. */
    private static void requireMillisecondResolution(Duration value, String name) {
        if (value.toMillis() < 1) {
            throw new IllegalArgumentException(name + " must be at least 1 ms, got " + value);
        }
    }

    private static void requirePositive(Duration value, String name) {
        if (value == null || value.isNegative() || value.isZero()) {
            throw new IllegalArgumentException(name + " must be a positive duration, got " + value);
        }
    }
}
