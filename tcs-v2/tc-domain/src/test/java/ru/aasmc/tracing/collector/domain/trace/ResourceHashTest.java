package ru.aasmc.tracing.collector.domain.trace;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ResourceHashTest {

    private static final byte[] RESOURCE = "service.name=idp-gateway".getBytes(StandardCharsets.UTF_8);
    private static final String SCHEMA_URL = "https://opentelemetry.io/schemas/1.37.0";

    @Test
    @DisplayName("равные байты и schema URL дают один хеш, даже из разных массивов")
    void given_equalInput_when_hashed_then_sameHash() {
        assertThat(ResourceHash.of(RESOURCE.clone(), SCHEMA_URL)).isEqualTo(ResourceHash.of(RESOURCE, SCHEMA_URL));
    }

    @Test
    @DisplayName("хеш — первые 8 байт SHA-256 от байтов с префиксом длины и schema URL")
    void given_input_when_hashed_then_documentedDigest() throws NoSuchAlgorithmException {
        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        sha256.update(ByteBuffer.allocate(4).putInt(RESOURCE.length).array());
        sha256.update(RESOURCE);
        sha256.update(SCHEMA_URL.getBytes(StandardCharsets.UTF_8));
        long expected = ByteBuffer.wrap(sha256.digest()).getLong();

        assertThat(ResourceHash.of(RESOURCE, SCHEMA_URL)).isEqualTo(new ResourceHash(expected));
    }

    @Test
    @DisplayName("другой schema URL или другие байты меняют хеш")
    void given_differentInput_when_hashed_then_differentHash() {
        ResourceHash hash = ResourceHash.of(RESOURCE, SCHEMA_URL);

        assertThat(ResourceHash.of(RESOURCE, "")).isNotEqualTo(hash);
        assertThat(ResourceHash.of("service.name=idp-auth".getBytes(StandardCharsets.UTF_8), SCHEMA_URL))
                .isNotEqualTo(hash);
    }

    @Test
    @DisplayName("перенос байтов между ресурсом и schema URL меняет хеш")
    void given_sameConcatenation_when_hashed_then_differentHash() {
        assertThat(ResourceHash.of("ab".getBytes(StandardCharsets.UTF_8), "c"))
                .isNotEqualTo(ResourceHash.of("a".getBytes(StandardCharsets.UTF_8), "bc"));
    }
}
