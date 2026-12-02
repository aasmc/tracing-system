package ru.aasmc.tracing.collector.domain.operation;

import static ru.aasmc.tracing.collector.domain.DomainViolationException.require;

import ru.aasmc.tracing.collector.domain.ViolationCode;

/**
 * Границы поиска трейсов одной бизнес-операции. Значение, разделяемое очень многими трейсами («хаб», например
 * идентификатор клиента, по ошибке настроенный как ключ корреляции), иначе подтянул бы тысячи трейсов. Оба лимита
 * положительные, а {@code maxTraces} меньше {@link Integer#MAX_VALUE}, потому что ради обнаружения достижения
 * лимита запрашивается на один трейс больше ({@code INVALID_WALK_LIMITS}).
 *
 * @param maxTraces максимум трейсов в операции
 * @param maxRounds максимум раундов поиска; каждый раунд следует значениям, найденным в предыдущем
 */
public record WalkLimits(int maxTraces, int maxRounds) {

    public WalkLimits {
        require(
                maxTraces >= 1 && maxRounds >= 1,
                ViolationCode.INVALID_WALK_LIMITS,
                "walk limits must be positive: max traces " + maxTraces + ", max rounds " + maxRounds);
        require(
                maxTraces < Integer.MAX_VALUE,
                ViolationCode.INVALID_WALK_LIMITS,
                "max traces must be below " + Integer.MAX_VALUE + ", because one trace more is looked up");
    }
}
