package ru.aasmc.tracing.collector.query;

/**
 * Коды ошибок прикладного API. Коды стабильны и показываются клиентам как есть; REST-слой сопоставляет каждому коду
 * свой HTTP-статус.
 */
public enum QueryErrorCode {
    /** Поиск по атрибутам запрошен без единственного критерия (HTTP 400). */
    NO_CRITERIA,

    /** Критериев больше, чем разрешено настройкой {@code tcs.query.max-criteria} (HTTP 400). */
    TOO_MANY_CRITERIA,

    /** Границы времени не разбираются как ISO-8601 или начало не раньше конца (HTTP 400). */
    INVALID_TIME_RANGE,

    /** Курсор страницы не декодируется (HTTP 400). */
    INVALID_CURSOR,

    /** Период аналитики не разбирается как положительная ISO-8601 длительность (HTTP 400). */
    INVALID_ANALYTICS_WINDOW,

    /** Период аналитики превышает развёрнутый максимум (HTTP 400). */
    ANALYTICS_WINDOW_TOO_LARGE,

    /** Параметр запроса не разбирается в объявленный тип (HTTP 400). */
    INVALID_REQUEST_PARAMETER,

    /** Идентификатор настройки в пути не является UUID (HTTP 400). */
    INVALID_SETTINGS_ID,

    /** Ключ фильтра или группировки не найден среди индексируемых ключей (HTTP 400). */
    UNKNOWN_ATTRIBUTE_KEY,

    /** Определение операции, указанное в виджете, не настроено (HTTP 400). */
    UNKNOWN_WIDGET_DEFINITION,

    /** Определение в фильтре важных операций не настроено (HTTP 400). */
    UNKNOWN_OPERATION_DEFINITION,

    /** Виджет с таким идентификатором не найден (HTTP 404). */
    WIDGET_NOT_FOUND,

    /** Правило важности с таким идентификатором не найдено (HTTP 404). */
    IMPORTANT_RULE_NOT_FOUND,

    /** Настройка была изменена после чтения версии клиентом (HTTP 409). */
    SETTINGS_VERSION_CONFLICT,

    /** Трейс с таким идентификатором не найден в окне хранения (HTTP 404). */
    TRACE_NOT_FOUND,

    /** Определение бизнес-операции с таким именем не настроено (HTTP 404). */
    UNKNOWN_DEFINITION
}
