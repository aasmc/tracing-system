package ru.aasmc.tracing.collector.query;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.opensearch.client.opensearch.OpenSearchClient;
import org.opensearch.client.opensearch._types.Conflicts;
import org.opensearch.client.opensearch._types.Refresh;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchIndexRepository;
import ru.aasmc.tracing.collector.opensearch.schema.OpenSearchSchemaProvisioner;

/** Очищает ordinary buckets, permanent important documents и settings перед и после каждого теста shared cluster. */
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
        deleteImportant(context);
        SpringExtension.getApplicationContext(context)
                .getBean(OpenSearchQueryFixtureWriter.class)
                .reset();
    }

    private static void deleteImportant(ExtensionContext context) {
        OpenSearchClient client = SpringExtension.getApplicationContext(context).getBean(OpenSearchClient.class);
        try {
            for (String family : List.of(
                    "important-attribute",
                    "important-span",
                    "important-resource",
                    "important-registry",
                    "settings",
                    "operation",
                    "operation-work",
                    "operation-checkpoint",
                    "lease")) {
                var response = client.deleteByQuery(delete -> delete.index("tc-" + family + "-v1")
                        .query(query -> query.matchAll(all -> all))
                        .conflicts(Conflicts.Abort)
                        .refresh(Refresh.True));
                if (!response.failures().isEmpty() || response.versionConflicts() > 0) {
                    throw new IllegalStateException("OpenSearch permanent fixture cleanup failed");
                }
            }
        } catch (IOException exception) {
            throw new UncheckedIOException("OpenSearch permanent fixture cleanup failed", exception);
        }
    }
}
