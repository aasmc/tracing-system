package ru.aasmc.tracing.collector.domain.trace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.aasmc.tracing.collector.testmodel.domain.Violations.assertViolation;

import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import ru.aasmc.tracing.collector.domain.ViolationCode;
import ru.aasmc.tracing.collector.testmodel.domain.DomainIds;

class TraceIdTest {

    private static final String HEX = "4bf92f3577b34da6a3ce929d0e0e4736";

    @Test
    @DisplayName("читает 16 байт OTLP и печатает их 32 строчными hex-символами")
    void given_sixteenBytes_when_fromBytes_then_sameBitsAsHex() {
        TraceId id = TraceId.fromBytes(HexFormat.of().parseHex(HEX));

        assertThat(id).isEqualTo(DomainIds.traceId(HEX));
        assertThat(id.toHex()).isEqualTo(HEX);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 8, 15, 17, 32})
    @DisplayName("отклоняет байты любой длины, кроме 16")
    void given_wrongByteCount_when_fromBytes_then_invalidTraceId(int length) {
        assertViolation(ViolationCode.INVALID_TRACE_ID, () -> TraceId.fromBytes(new byte[length]));
    }

    @Test
    @DisplayName("отклоняет 16 нулевых байт")
    void given_zeroBytes_when_fromBytes_then_invalidTraceId() {
        assertViolation(ViolationCode.INVALID_TRACE_ID, () -> TraceId.fromBytes(new byte[16]));
    }

    @Test
    @DisplayName("отсутствующий массив или текст — ошибка программиста")
    void given_null_when_readOrParsed_then_nullPointerException() {
        assertThatThrownBy(() -> TraceId.fromBytes(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> TraceId.parse(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("разбирает hex в нижнем и верхнем регистре в одни и те же 128 бит")
    void given_hexInEitherCase_when_parse_then_sameId() {
        TraceId expected = DomainIds.traceId(HEX);

        assertThat(TraceId.parse(HEX)).isEqualTo(expected);
        assertThat(TraceId.parse(HEX.toUpperCase(Locale.ROOT))).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0000000000000001000000000000000f", "ffffffffffffffff8000000000000000"})
    @DisplayName("печатает 32 строчных hex-символа с ведущими нулями")
    void given_id_when_toHex_then_originalHex(String hex) {
        TraceId id = DomainIds.traceId(hex);

        assertThat(id.toHex()).isEqualTo(hex);
        assertThat(id.toString()).isEqualTo(hex);
    }

    @ParameterizedTest
    @EmptySource
    @ValueSource(
            strings = {
                "4bf92f3577b34da6a3ce929d0e0e473",
                "4bf92f3577b34da6a3ce929d0e0e47361",
                "4bf92f3577b34da6a3ce929d0e0e473g",
                "+bf92f3577b34da6a3ce929d0e0e4736",
                "00000000000000000000000000000000"
            })
    @DisplayName("отклоняет неверную длину, не-hex символ и нулевой идентификатор")
    void given_invalidHex_when_parse_then_invalidTraceId(String hex) {
        assertViolation(ViolationCode.INVALID_TRACE_ID, () -> TraceId.parse(hex));
    }

    @Test
    @DisplayName("отклоняет нулевой идентификатор при сборке из битов")
    void given_zeroBits_when_constructed_then_invalidTraceId() {
        assertViolation(ViolationCode.INVALID_TRACE_ID, () -> new TraceId(0, 0));
    }

    @Test
    @DisplayName("преобразуется в UUID и обратно с теми же 128 битами")
    void given_id_when_convertedToUuidAndBack_then_sameBits() {
        TraceId id = DomainIds.traceId(HEX);
        UUID uuid = UUID.fromString("4bf92f35-77b3-4da6-a3ce-929d0e0e4736");

        assertThat(id.toUuid()).isEqualTo(uuid);
        assertThat(TraceId.fromUuid(uuid)).isEqualTo(id);
    }

    @Test
    @DisplayName("упорядочивает идентификаторы как беззнаковые байты — порядок uuid в PostgreSQL")
    void given_ids_when_sorted_then_unsignedByteOrder() {
        List<TraceId> ascending = List.of(
                        "0".repeat(31) + "1",
                        "0".repeat(16) + "f".repeat(16),
                        "7" + "f".repeat(15) + "0".repeat(16),
                        "8" + "0".repeat(31),
                        "f".repeat(32))
                .stream()
                .map(DomainIds::traceId)
                .toList();

        assertThat(ascending.reversed().stream().sorted().toList()).isEqualTo(ascending);
    }
}
