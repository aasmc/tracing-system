package ru.aasmc.tracing.collector.domain.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noCodeUnits;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** {@code tc-domain} остаётся независимым от фреймворков. Обычный JUnit: ArchUnit анализирует байткод, контекст не нужен. */
class DomainArchitectureTest {

    private static final JavaClasses DOMAIN = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("ru.aasmc.tracing.collector.domain");

    @Test
    @DisplayName("основной код домена не зависит от Spring, JDBC, Kafka и Jackson")
    void given_domainMainCode_when_analysed_then_noFrameworkDependencies() {
        ArchRule rule = noClasses()
                .that()
                .resideInAPackage("ru.aasmc.tracing.collector.domain..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        "org.springframework..",
                        "java.sql..",
                        "javax.sql..",
                        "org.apache.kafka..",
                        "tools.jackson..",
                        "com.fasterxml.jackson..");

        rule.check(DOMAIN);
    }

    @Test
    @DisplayName("ни одно поле не Optional и ни один метод не принимает Optional параметром")
    void given_domainMainCode_when_analysed_then_optionalOnlyAsReturnType() {
        noFields()
                .should()
                .haveRawType(Optional.class)
                .because("Optional is a return type only, never a field or record component")
                .check(DOMAIN);
        noCodeUnits()
                .should(haveParameterOf(Optional.class))
                .because("an optional parameter is an overload or a documented absent state, not an Optional")
                .check(DOMAIN);
    }

    private static ArchCondition<JavaCodeUnit> haveParameterOf(Class<?> type) {
        return new ArchCondition<>("have a parameter of type " + type.getSimpleName()) {
            @Override
            public void check(JavaCodeUnit unit, ConditionEvents events) {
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
