package ru.aasmc.tracing.collector.domain.trace;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class SpanKindTest {

    @ParameterizedTest
    @EnumSource(SpanKind.class)
    @DisplayName("каждый вид проходит туда-обратно через свой код OTLP")
    void given_kind_when_codeRoundTrip_then_sameKind(SpanKind kind) {
        assertThat(SpanKind.fromCode(kind.code())).isEqualTo(kind);
    }

    @Test
    @DisplayName("использует коды OTLP")
    void given_kinds_when_code_then_otlpCodes() {
        assertThat(SpanKind.UNSPECIFIED.code()).isZero();
        assertThat(SpanKind.SERVER.code()).isEqualTo(2);
        assertThat(SpanKind.CONSUMER.code()).isEqualTo(5);
    }

    @Test
    @DisplayName("неизвестный этой версии код вида становится UNSPECIFIED, и спан всё равно сохраняется")
    void given_unknownCode_when_fromCode_then_unspecified() {
        assertThat(SpanKind.fromCode(6)).isEqualTo(SpanKind.UNSPECIFIED);
        assertThat(SpanKind.fromCode(-1)).isEqualTo(SpanKind.UNSPECIFIED);
    }
}
