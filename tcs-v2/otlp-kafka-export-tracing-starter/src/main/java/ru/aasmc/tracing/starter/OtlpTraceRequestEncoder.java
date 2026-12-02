package ru.aasmc.tracing.starter;

import io.opentelemetry.exporter.internal.otlp.traces.TraceRequestMarshaler;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Collection;

/**
 * Кодирует спаны в protobuf-форму OTLP {@code ExportTraceServiceRequest} собственным кодировщиком OpenTelemetry SDK,
 * поэтому байты в точности те, что отправил бы OTLP-экспортёр SDK.
 */
final class OtlpTraceRequestEncoder {

    private OtlpTraceRequestEncoder() {}

    /** Байты запроса, со спанами, сгруппированными сначала по ресурсу, затем по области видимости инструментации. */
    static byte[] encode(Collection<SpanData> spans) {
        TraceRequestMarshaler request = TraceRequestMarshaler.create(spans);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(request.getBinarySerializedSize());
        try {
            request.writeBinaryTo(bytes);
        } catch (IOException exception) {
            // запись в память не может завершиться ошибкой; исключение приходит только из сигнатуры метода
            throw new UncheckedIOException(exception);
        }
        return bytes.toByteArray();
    }
}
