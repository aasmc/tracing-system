package ru.aasmc.tracing.collector.opensearch;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensearch.client.opensearch._types.aggregations.CardinalityAggregation;
import ru.aasmc.tracing.collector.persistence.JdbcAnalyticsRepository;

/** Запрещает возврат JDBC-зависимостей в production OpenSearch адаптеры без запуска Spring context. */
class OpenSearchDependencyArchitectureTest {

    private static final JavaClasses MAIN = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("ru.aasmc.tracing.collector.opensearch");

    @Test
    @DisplayName("production tc-opensearch не зависит от org.springframework.jdbc")
    void noSpringJdbcDependencies() {
        noClasses()
                .that()
                .resideInAnyPackage("ru.aasmc.tracing.collector.opensearch..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("org.springframework.jdbc..")
                .check(MAIN);
    }

    @Test
    @DisplayName("production tc-opensearch не зависит от JDBC analytics adapter")
    void noJdbcAnalyticsDependencies() {
        noClasses()
                .that()
                .resideInAnyPackage("ru.aasmc.tracing.collector.opensearch..")
                .should()
                .dependOnClassesThat()
                .haveFullyQualifiedName(JdbcAnalyticsRepository.class.getName())
                .check(MAIN);
    }

    @Test
    @DisplayName("exact analytics не использует приближённую cardinality агрегацию")
    void noApproximateCardinality() {
        noClasses()
                .that()
                .resideInAnyPackage("ru.aasmc.tracing.collector.opensearch..")
                .should()
                .dependOnClassesThat()
                .haveFullyQualifiedName(CardinalityAggregation.class.getName())
                .check(MAIN);
    }
}
