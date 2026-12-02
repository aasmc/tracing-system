package ru.aasmc.tracing.collector.domain.attribute;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class SearchableKeysTest {

    @Test
    @DisplayName("ключи продюсера и настроенные ключи поисковые, остальные — нет")
    void given_declaredAndConfigured_when_of_then_union() {
        SearchableKeys keys =
                SearchableKeys.of(List.of("user_id", "idp.auth_session_id"), List.of("tenant", "user_id"));

        assertThat(keys.keys()).containsExactlyInAnyOrder("user_id", "idp.auth_session_id", "tenant");
        assertThat(keys.contains("tenant")).isTrue();
        assertThat(keys.contains("otp.attempt")).isFalse();
    }

    @Test
    @DisplayName("любая сторона может быть пустой")
    void given_emptyInputs_when_of_then_otherSideOrNothing() {
        assertThat(SearchableKeys.of(List.of(), List.of("tenant")).keys()).containsExactly("tenant");
        assertThat(SearchableKeys.of(List.of("user_id"), List.of()).keys()).containsExactly("user_id");
        assertThat(SearchableKeys.of(List.of(), List.of()).contains("user_id")).isFalse();
    }
}
