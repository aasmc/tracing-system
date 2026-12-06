package ru.aasmc.tracing.collector.query;

import java.time.Instant;
import ru.aasmc.tracing.collector.domain.operation.DefinitionFingerprint;
import ru.aasmc.tracing.collector.persistence.OperationProjectionRepository;

/** Изолирует time-travel fixtures: каждый тест начинает с пустой проекции при текущем fingerprint. */
final class ProjectionTestSupport {

    private ProjectionTestSupport() {}

    static void reset(OperationProjectionRepository repository, BusinessOperationProperties properties) {
        Instant now = Instant.now();
        properties
                .definitions()
                .forEach(definition -> repository.resetProjection(
                        definition.name(), DefinitionFingerprint.of(definition.toDomain()), now));
    }
}
