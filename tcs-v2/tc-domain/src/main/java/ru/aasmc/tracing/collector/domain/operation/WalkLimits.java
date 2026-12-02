package ru.aasmc.tracing.collector.domain.operation;

import static ru.aasmc.tracing.collector.domain.DomainViolationException.require;

import ru.aasmc.tracing.collector.domain.ViolationCode;

/**
 * Bounds on the search for the traces of one business operation. A value shared by very many traces (a "hub", e.g. a
 * client id configured as a correlation key by mistake) would otherwise pull in thousands of traces. Both limits are
 * positive, and {@code maxTraces} is below {@link Integer#MAX_VALUE} because one trace more than it is looked up to
 * notice that the limit was reached ({@code INVALID_WALK_LIMITS}).
 *
 * @param maxTraces the most traces an operation holds
 * @param maxRounds the most search rounds; each round follows the values found in the previous one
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
