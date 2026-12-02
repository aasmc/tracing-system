package ru.aasmc.tracing.collector.testmodel.db;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;

/**
 * Создаёт партиции для тестов персистентности через {@link PartitionRepository#ensure} — тем же путём, что и
 * боевое обслуживание, — поэтому тестам не нужен рукописный SQL партиций.
 */
public final class TestPartitions {

    private final PartitionRepository partitions;

    public TestPartitions(PartitionRepository partitions) {
        this.partitions = Objects.requireNonNull(partitions, "partitions");
    }

    /**
     * Создаёт партиции обеих таблиц данных, покрывающие диапазон, с выравниванием наружу по сетке ширины.
     *
     * @param from начало покрываемого диапазона
     * @param until конец покрываемого диапазона
     * @param width ширина партиции
     * @return число созданных партиций
     */
    public int ensure(Instant from, Instant until, Duration width) {
        return partitions.ensure(from, until, width);
    }
}
