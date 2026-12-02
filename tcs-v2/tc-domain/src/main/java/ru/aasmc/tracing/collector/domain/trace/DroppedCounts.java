package ru.aasmc.tracing.collector.domain.trace;

/**
 * Сколько атрибутов, событий и связей производитель отбросил из спана из-за собственных лимитов. Счётчики —
 * {@code long}, потому что OTLP передаёт их как беззнаковые 32-битные числа.
 *
 * @param attributes отброшенные атрибуты
 * @param events отброшенные события
 * @param links отброшенные связи
 */
public record DroppedCounts(long attributes, long events, long links) {

    public static final DroppedCounts NONE = new DroppedCounts(0, 0, 0);
}
