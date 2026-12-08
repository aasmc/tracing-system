package ru.aasmc.tracing.collector.opensearch.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class IndexNamesTest {

    private static final String PREFIX = "tc-test-span-v1-";

    @Test
    @DisplayName("UTC-бакет округляется к десяти минутам и восстанавливает обе границы")
    void given_instantInsideBucket_when_roundTripped_then_exactUtcBoundsAreRestored() {
        Instant input = Instant.parse("2026-03-08T02:09:59.999999999Z");

        IndexNames.Bucket bucket = IndexNames.bucket(PREFIX, input);

        assertThat(bucket.name()).isEqualTo("tc-test-span-v1-20260308t020000z");
        assertThat(bucket.lowerBound()).isEqualTo(Instant.parse("2026-03-08T02:00:00Z"));
        assertThat(bucket.upperBound()).isEqualTo(Instant.parse("2026-03-08T02:10:00Z"));
        assertThat(IndexNames.parseBucket(PREFIX, bucket.name())).isEqualTo(bucket);
    }

    @Test
    @DisplayName("Граница бакета и время до эпохи не зависят от часового пояса JVM")
    void given_bucketBoundaryAndPreEpochInstant_when_named_then_boundsAreExact() {
        IndexNames.Bucket boundary = IndexNames.bucket(PREFIX, Instant.parse("2026-12-07T21:40:00Z"));
        IndexNames.Bucket preEpoch = IndexNames.bucket(PREFIX, Instant.parse("1969-12-31T23:59:59Z"));

        assertThat(boundary.lowerBound()).isEqualTo(Instant.parse("2026-12-07T21:40:00Z"));
        assertThat(boundary.upperBound()).isEqualTo(Instant.parse("2026-12-07T21:50:00Z"));
        assertThat(preEpoch.name()).isEqualTo("tc-test-span-v1-19691231t235000z");
        assertThat(preEpoch.upperBound()).isEqualTo(Instant.EPOCH);
    }

    @Test
    @DisplayName("Demo retention использует согласованную одноминутную bucket-сетку")
    void given_customWidth_when_roundTripped_then_sameGridIsUsed() {
        Instant input = Instant.parse("2026-03-08T02:09:59.999999999Z");

        IndexNames.Bucket bucket = IndexNames.bucket(PREFIX, input, Duration.ofMinutes(1));

        assertThat(bucket.name()).isEqualTo("tc-test-span-v1-20260308t020900z");
        assertThat(bucket.upperBound()).isEqualTo(Instant.parse("2026-03-08T02:10:00Z"));
        assertThat(IndexNames.parseBucket(PREFIX, bucket.name(), Duration.ofMinutes(1)))
                .isEqualTo(bucket);
        assertThatThrownBy(() -> IndexNames.bucket(PREFIX, input, Duration.ofMillis(1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "tc-test-span-v1-20260308T020000Z",
                "tc-test-span-v1-20260308t020100z",
                "tc-test-span-v1-20260230t020000z",
                "tc-test-span-v1-20260308t020000",
                "tc-test-span-v1-20260308t020000z-extra",
                "tc-test-attribute-v1-20260308t020000z"
            })
    @DisplayName("Неканонические и несуществующие имена бакетов отклоняются")
    void given_invalidBucketName_when_parsed_then_fails(String name) {
        assertThatThrownBy(() -> IndexNames.parseBucket(PREFIX, name))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid OpenSearch bucket name");
    }
}
