package ru.aasmc.tracing.collector.domain.operation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static ru.aasmc.tracing.collector.testmodel.domain.Violations.assertViolation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import ru.aasmc.tracing.collector.domain.ViolationCode;

class BusinessOperationDefinitionTest {

    private static final List<String> KEYS = List.of("idp.auth_session_id", "oauth.authorization_code");

    @Test
    @DisplayName("первый ключ — первичный; ключи — неизменяемая копия")
    void given_keys_when_constructed_then_firstIsPrimaryAndCopied() {
        List<String> keys = new ArrayList<>(KEYS);
        BusinessOperationDefinition definition = new BusinessOperationDefinition("idp.login", "login", keys);

        keys.clear();

        assertThat(definition.primaryKey()).isEqualTo("idp.auth_session_id");
        assertThat(definition.keys()).isEqualTo(KEYS);
        assertThatThrownBy(() -> definition.keys().add("x")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("знает свои ключи")
    void given_definition_when_hasKey_then_onlyItsKeys() {
        BusinessOperationDefinition definition = new BusinessOperationDefinition("idp.login", "", KEYS);

        assertThat(definition.hasKey("oauth.authorization_code")).isTrue();
        assertThat(definition.hasKey("user_id")).isFalse();
    }

    @Test
    @DisplayName("отсутствующее имя, описание, список ключей или ключ — ошибка программиста")
    void given_nulls_when_constructed_then_nullPointerException() {
        assertThatThrownBy(() -> new BusinessOperationDefinition(null, "", KEYS))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new BusinessOperationDefinition("op", null, KEYS))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new BusinessOperationDefinition("op", "", null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new BusinessOperationDefinition("op", "", Arrays.asList("a", null)))
                .isInstanceOf(NullPointerException.class);
    }

    @ParameterizedTest
    @EmptySource
    @ValueSource(strings = {" ", "\t"})
    @DisplayName("отклоняет пустое имя")
    void given_blankName_when_constructed_then_invalidDefinition(String name) {
        assertViolation(
                ViolationCode.INVALID_OPERATION_DEFINITION, () -> new BusinessOperationDefinition(name, "", KEYS));
    }

    @Test
    @DisplayName("отклоняет пустой список ключей, пустые и повторные ключи")
    void given_badKeys_when_constructed_then_invalidDefinition() {
        assertViolation(
                ViolationCode.INVALID_OPERATION_DEFINITION, () -> new BusinessOperationDefinition("op", "", List.of()));
        assertViolation(
                ViolationCode.INVALID_OPERATION_DEFINITION,
                () -> new BusinessOperationDefinition("op", "", List.of("a", " ")));
        assertViolation(
                ViolationCode.INVALID_OPERATION_DEFINITION,
                () -> new BusinessOperationDefinition("op", "", List.of("a", "b", "a")));
    }
}
