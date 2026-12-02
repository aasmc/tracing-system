package ru.aasmc.tracing.collector.query;

import java.util.HexFormat;
import java.util.concurrent.ThreadLocalRandom;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;

/**
 * Уникальные идентификаторы трейсов и спанов на тест (контейнеры переиспользуются между запусками, поэтому
 * изоляция — только уникальными данными). Случайные 128/64 бита: вероятность нуля или повтора пренебрежима.
 */
final class TestTraces {

    private static final HexFormat HEX = HexFormat.of();

    private TestTraces() {}

    static TraceId traceId() {
        return DomainIds.traceId(HEX.toHexDigits(ThreadLocalRandom.current().nextLong())
                + HEX.toHexDigits(ThreadLocalRandom.current().nextLong()));
    }

    static SpanId spanId() {
        return DomainIds.spanId(HEX.toHexDigits(ThreadLocalRandom.current().nextLong()));
    }

    /** Ресурсный хеш в виде ключа отображения ресурсов представления трейса: 16 hex-символов в нижнем регистре. */
    static String hashHex(long hash) {
        return HEX.toHexDigits(hash);
    }
}
