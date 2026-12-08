package ru.aasmc.tracing.collector.query;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchIndexRepository;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchSchemaProvisioner;

/** Удаляет ordinary buckets через production repository перед и после каждого теста, изолируя shared cluster. */
final class OpenSearchFixtureCleanupExtension implements BeforeEachCallback, AfterEachCallback {

    @Override
    public void beforeEach(ExtensionContext context) {
        deleteOrdinary(context);
    }

    @Override
    public void afterEach(ExtensionContext context) {
        deleteOrdinary(context);
    }

    private static void deleteOrdinary(ExtensionContext context) {
        OpenSearchIndexRepository indices =
                SpringExtension.getApplicationContext(context).getBean(OpenSearchIndexRepository.class);
        for (String family : List.of("span", "attribute", "resource")) {
            indices.ordinaryBuckets(family).forEach(indices::deleteBucket);
            indices.reconcileReadAlias(family, Set.of());
        }
        SpringExtension.getApplicationContext(context)
                .getBean(OpenSearchSchemaProvisioner.class)
                .provision();
        SpringExtension.getApplicationContext(context)
                .getBean(OpenSearchQueryFixtureWriter.class)
                .reset();
    }
}
