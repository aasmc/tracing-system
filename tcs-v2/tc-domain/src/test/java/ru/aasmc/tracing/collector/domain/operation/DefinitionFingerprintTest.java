package ru.aasmc.tracing.collector.domain.operation;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class DefinitionFingerprintTest {

    @Test
    @DisplayName("fingerprint учитывает имя, описание, порядок ключей и границы значений")
    void completeDefinitionChangesFingerprint() {
        BusinessOperationDefinition base =
                new BusinessOperationDefinition("idp.login", "Login", java.util.List.of("a", "b"));

        assertThat(DefinitionFingerprint.of(base))
                .isEqualTo(DefinitionFingerprint.of(
                        new BusinessOperationDefinition("idp.login", "Login", java.util.List.of("a", "b"))))
                .isNotEqualTo(DefinitionFingerprint.of(
                        new BusinessOperationDefinition("idp.login", "Other", java.util.List.of("a", "b"))))
                .isNotEqualTo(DefinitionFingerprint.of(
                        new BusinessOperationDefinition("idp.login", "Login", java.util.List.of("b", "a"))))
                .isNotEqualTo(DefinitionFingerprint.of(
                        new BusinessOperationDefinition("idp.login", "Login", java.util.List.of("a:b"))))
                .isNotEqualTo(DefinitionFingerprint.of(
                        new BusinessOperationDefinition("other", "Login", java.util.List.of("a", "b"))));
    }
}
