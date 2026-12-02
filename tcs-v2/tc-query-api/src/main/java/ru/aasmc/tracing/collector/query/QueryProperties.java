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
        Duration attributeKeysCacheTtl) {

    public QueryProperties {
        requirePositive(statementTimeout, "statementTimeout");
        requirePositive(clockSkewAllowance, "clockSkewAllowance");
        requirePositive(attributeKeysCacheTtl, "attributeKeysCacheTtl");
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
    }

    private static void requirePositive(Duration value, String name) {
        if (value == null || value.isNegative() || value.isZero()) {
            throw new IllegalArgumentException(name + " must be a positive duration, got " + value);
        }
    }
}
