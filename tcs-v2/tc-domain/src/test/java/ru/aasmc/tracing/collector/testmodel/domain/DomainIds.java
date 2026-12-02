package ru.aasmc.tracing.collector.testmodel.domain;

import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/** Ids for tests, built from hex without the production parsers (which are under test). */
public final class DomainIds {

    private DomainIds() {}

    public static TraceId traceId(String hex32) {
        return new TraceId(
                Long.parseUnsignedLong(hex32.substring(0, 16), 16), Long.parseUnsignedLong(hex32.substring(16), 16));
    }

    public static SpanId spanId(String hex16) {
        return new SpanId(Long.parseUnsignedLong(hex16, 16));
    }
}
