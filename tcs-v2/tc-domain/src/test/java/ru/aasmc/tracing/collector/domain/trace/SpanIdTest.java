package ru.aasmc.tracing.collector.domain.trace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.aasmc.tracing.collector.testmodel.domain.Violations.assertViolation;

import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import ru.aasmc.tracing.collector.domain.ViolationCode;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;

class SpanIdTest {

    private static final String HEX = "00f067aa0ba902b7";

    @Test
    @DisplayName("читает 8 байт OTLP и печатает их 16 строчными hex-символами")
    void given_eightBytes_when_fromBytes_then_sameBitsAsHex() {
        SpanId id = SpanId.fromBytes(HexFormat.of().parseHex(HEX));

        assertThat(id).isEqualTo(DomainIds.spanId(HEX));
        assertThat(id.toHex()).isEqualTo(HEX);
        assertThat(id.toString()).isEqualTo(HEX);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 7, 9, 16})
    @DisplayName("отклоняет байты любой длины, кроме 8")
    void given_wrongByteCount_when_fromBytes_then_invalidSpanId(int length) {
        assertViolation(ViolationCode.INVALID_SPAN_ID, () -> SpanId.fromBytes(new byte[length]));
    }

    @Test
    @DisplayName("отклоняет 8 нулевых байт")
    void given_zeroBytes_when_fromBytes_then_invalidSpanId() {
        assertViolation(ViolationCode.INVALID_SPAN_ID, () -> SpanId.fromBytes(new byte[8]));
    }

    @Test
    @DisplayName("отсутствующий массив или текст — ошибка программиста")
    void given_null_when_readOrParsed_then_nullPointerException() {
        assertThatThrownBy(() -> SpanId.fromBytes(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> SpanId.parentFromBytes(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> SpanId.parse(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("родитель корневого спана — пустые или 8 нулевых байт — читается как отсутствующий")
    void given_emptyOrZeroParent_when_parentFromBytes_then_empty() {
        assertThat(SpanId.parentFromBytes(new byte[0])).isEmpty();
        assertThat(SpanId.parentFromBytes(new byte[8])).isEmpty();
    }

    @Test
    @DisplayName("любой другой родитель читается как идентификатор спана, поэтому битый отклоняется")
    void given_parentBytes_when_parentFromBytes_then_readLikeSpanId() {
        assertThat(SpanId.parentFromBytes(HexFormat.of().parseHex(HEX))).contains(DomainIds.spanId(HEX));
        assertViolation(ViolationCode.INVALID_SPAN_ID, () -> SpanId.parentFromBytes(new byte[3]));
    }

    @Test
    @DisplayName("разбирает hex обоих регистров; идентификаторы от 8000000000000000 — отрицательные long")
    void given_hexInEitherCase_when_parse_then_sameId() {
        assertThat(SpanId.parse(HEX)).isEqualTo(DomainIds.spanId(HEX));
        assertThat(SpanId.parse(HEX.toUpperCase(Locale.ROOT))).isEqualTo(DomainIds.spanId(HEX));
        assertThat(SpanId.parse("ffffffffffffffff").value()).isEqualTo(-1L);
        assertThat(new SpanId(-1L).toHex()).isEqualTo("ffffffffffffffff");
    }

    @ParameterizedTest
    @EmptySource
    @ValueSource(
            strings = {
                "00f067aa0ba902b",
                "00f067aa0ba902b70",
                "00f067aa0ba902bz",
                "+0f067aa0ba902b7",
                "0000000000000000"
            })
    @DisplayName("отклоняет неверную длину, не-hex символ и нулевой идентификатор")
    void given_invalidHex_when_parse_then_invalidSpanId(String hex) {
        assertViolation(ViolationCode.INVALID_SPAN_ID, () -> SpanId.parse(hex));
    }

    @Test
    @DisplayName("отклоняет ноль при сборке из битов")
    void given_zero_when_constructed_then_invalidSpanId() {
        assertViolation(ViolationCode.INVALID_SPAN_ID, () -> new SpanId(0));
    }

    @Test
    @DisplayName("упорядочивает идентификаторы как беззнаковые числа")
    void given_ids_when_sorted_then_unsignedOrder() {
        List<SpanId> ascending =
                List.of(new SpanId(1), new SpanId(Long.MAX_VALUE), new SpanId(Long.MIN_VALUE), new SpanId(-1));

        assertThat(ascending.reversed().stream().sorted().toList()).isEqualTo(ascending);
    }
}
