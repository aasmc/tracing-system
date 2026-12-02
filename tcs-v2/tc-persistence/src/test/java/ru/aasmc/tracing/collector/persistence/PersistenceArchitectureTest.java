package ru.aasmc.tracing.collector.persistence;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noCodeUnits;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Машинно проверяемая часть соглашений слоя персистентности. Обычный JUnit: ArchUnit анализирует байт-код,
 * контекст не нужен.
 */
class PersistenceArchitectureTest {

    private static final JavaClasses MAIN = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("ru.aasmc.tracing.collector.persistence");

    @Test
    @DisplayName("ни одно поле не Optional и ни один метод не принимает Optional параметром")
    void given_mainCode_when_analysed_then_optionalOnlyAsReturnType() {
        noFields()
                .should()
                .haveRawType(Optional.class)
                .because("Optional is a return type only, never a field")
                .check(MAIN);
        noMethods()
                .should(haveParameterOf(Optional.class))
                .because("an optional parameter is an overload or a documented absent state, not an Optional")
                .check(MAIN);
    }

    @Test
    @DisplayName(
            "основной код не использует сырые JdbcTemplate и JdbcOperations — только шаблон с именованными параметрами")
    void given_mainCode_when_analysed_then_noRawJdbcTemplate() {
        noFields()
                .should()
                .haveRawType(JdbcTemplate.class)
                .orShould()
                .haveRawType(JdbcOperations.class)
                .because("SQL goes through NamedParameterJdbcTemplate with named parameters")
                .check(MAIN);
        noCodeUnits()
                .should(haveParameterOf(JdbcTemplate.class))
                .orShould(haveParameterOf(JdbcOperations.class))
                .because("SQL goes through NamedParameterJdbcTemplate with named parameters")
                .check(MAIN);
    }

    private static <T extends JavaCodeUnit> ArchCondition<T> haveParameterOf(Class<?> type) {
        return new ArchCondition<>("have a parameter of type " + type.getSimpleName()) {
            @Override
            public void check(T unit, ConditionEvents events) {
                boolean found =
                        unit.getRawParameterTypes().stream().anyMatch(candidate -> candidate.isEquivalentTo(type));
                events.add(new SimpleConditionEvent(
                        unit,
                        found,
                        unit.getFullName() + (found ? " has" : " has no") + " a " + type.getSimpleName()
                                + " parameter"));
            }
        };
    }
}
