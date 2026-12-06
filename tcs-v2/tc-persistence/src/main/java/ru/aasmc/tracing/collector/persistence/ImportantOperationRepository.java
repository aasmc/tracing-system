package ru.aasmc.tracing.collector.persistence;

import java.time.Instant;
import java.util.List;

/** Читает операции с хотя бы одним unexpired important member без обхода графа. */
public interface ImportantOperationRepository {

    List<StoredOperation> search(ImportantOperationFilter filter, Instant now, int limit);

    List<StoredOperation> search(
            ImportantOperationFilter filter, Instant now, ImportantOperationPosition after, int limit);
}
