package ru.aasmc.tracing.starter;

import io.opentelemetry.exporter.internal.otlp.traces.TraceRequestMarshaler;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Collection;

/**
 * Encodes spans as the protobuf form of an OTLP {@code ExportTraceServiceRequest}, with the OpenTelemetry SDK's own
 * encoder, so the bytes are exactly what the SDK's OTLP exporter would send.
 */
final class OtlpTraceRequestEncoder {

    private OtlpTraceRequestEncoder() {}

    /** The request bytes, with the spans grouped by resource and then by instrumentation scope. */
    static byte[] encode(Collection<SpanData> spans) {
        TraceRequestMarshaler request = TraceRequestMarshaler.create(spans);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(request.getBinarySerializedSize());
        try {
            request.writeBinaryTo(bytes);
        } catch (IOException exception) {
            // writing to memory does not fail; the exception only comes from the method signature
            throw new UncheckedIOException(exception);
        }
        return bytes.toByteArray();
    }
}
