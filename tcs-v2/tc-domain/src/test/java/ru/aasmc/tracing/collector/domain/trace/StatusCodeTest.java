package ru.aasmc.tracing.collector.domain.trace;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class StatusCodeTest {

    @ParameterizedTest
    @EnumSource(StatusCode.class)
    @DisplayName("каждый код статуса проходит туда-обратно через свой код OTLP")
    void given_statusCode_when_codeRoundTrip_then_sameStatusCode(StatusCode statusCode) {
        assertThat(StatusCode.fromCode(statusCode.code())).isEqualTo(statusCode);
    }

    @Test
    @DisplayName("использует коды OTLP")
    void given_statusCodes_when_code_then_otlpCodes() {
        assertThat(StatusCode.UNSET.code()).isZero();
        assertThat(StatusCode.OK.code()).isEqualTo(1);
        assertThat(StatusCode.ERROR.code()).isEqualTo(2);
    }

    @Test
    @DisplayName("неизвестный этой версии код статуса становится UNSET, и спан всё равно сохраняется")
    void given_unknownCode_when_fromCode_then_unset() {
        assertThat(StatusCode.fromCode(3)).isEqualTo(StatusCode.UNSET);
    }
}
