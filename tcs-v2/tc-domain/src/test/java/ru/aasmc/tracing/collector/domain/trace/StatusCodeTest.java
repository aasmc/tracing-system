package ru.aasmc.tracing.collector.domain.trace;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class StatusCodeTest {

    @ParameterizedTest
    @EnumSource(StatusCode.class)
    @DisplayName("every status code round-trips through its OTLP code")
    void given_statusCode_when_codeRoundTrip_then_sameStatusCode(StatusCode statusCode) {
        assertThat(StatusCode.fromCode(statusCode.code())).isEqualTo(statusCode);
    }

    @Test
    @DisplayName("uses the OTLP codes")
    void given_statusCodes_when_code_then_otlpCodes() {
        assertThat(StatusCode.UNSET.code()).isZero();
        assertThat(StatusCode.OK.code()).isEqualTo(1);
        assertThat(StatusCode.ERROR.code()).isEqualTo(2);
    }

    @Test
    @DisplayName("a code this version does not know is UNSET, so the span is still stored")
    void given_unknownCode_when_fromCode_then_unset() {
        assertThat(StatusCode.fromCode(3)).isEqualTo(StatusCode.UNSET);
    }
}
