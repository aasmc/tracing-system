package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.aasmc.tracing.collector.testmodel.ingest.GoldenFiles;
import ru.aasmc.tracing.collector.testmodel.ingest.IdpOtlpRecords;
import ru.aasmc.tracing.collector.testmodel.ingest.OtlpRecords;
import ru.aasmc.tracing.starter.KafkaSpanExporter;

/**
 * Золотой контракт провода: записи, которые стартер строит для сценария IdP, не меняются без явной перегенерации
 * файлов ({@code -Dtcs.golden.regenerate=true}). Обычный JUnit без брокера и контекста: байты строятся в памяти.
 */
class IdpGoldenRecordsTest {

    @Test
    @DisplayName("свежезакодированные записи IdP совпадают с золотыми файлами байт в байт")
    void given_idpScenario_when_encodedByStarter_then_matchesGoldenFiles() {
        for (IdpOtlpRecords.Golden golden : IdpOtlpRecords.all()) {
            GoldenFiles.assertMatches(golden.name(), golden.record().value());
        }
    }

    @Test
    @DisplayName(
            "записи IdP следуют проводному контракту: топик, идентификатор трейса в ключе, поисковые ключи в заголовках")
    void given_idpScenario_when_encoded_then_keyAndHeadersFollowTheWireContract() {
        for (IdpOtlpRecords.Golden golden : IdpOtlpRecords.all()) {
            ConsumerRecord<String, byte[]> record = golden.record();
            assertThat(record.topic()).isEqualTo(OtlpRecords.TOPIC);
            assertThat(record.key()).isEqualTo(golden.traceIdHex());
            assertThat(record.timestamp()).isPositive();
            List<String> headers = headerValues(record);
            assertThat(headers)
                    .as("searchable key headers of %s", golden.name())
                    .containsExactlyInAnyOrderElementsOf(golden.searchableKeys());
        }
    }

    private static List<String> headerValues(ConsumerRecord<String, byte[]> record) {
        List<String> values = new ArrayList<>();
        for (Header header : record.headers().headers(KafkaSpanExporter.SEARCHABLE_ATTRIBUTE_HEADER)) {
            values.add(new String(header.value(), StandardCharsets.UTF_8));
        }
        return values;
    }
}
