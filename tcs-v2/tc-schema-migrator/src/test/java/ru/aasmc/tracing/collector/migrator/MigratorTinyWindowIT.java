package ru.aasmc.tracing.collector.migrator;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import ru.aasmc.tracing.testinfra.JdbcProbe;

/**
 * Старт мигратора с крошечным окном и субсекундной шириной партиций: отдельный контекст (свои свойства),
 * создаёт лишь несколько партиций вокруг текущего момента.
 */
@MigratorIT
@TestPropertySource(
        properties = {
            "tcs.retention.window=1s",
            "tcs.retention.partitions-ahead=1s",
            "tcs.retention.partition-width=500ms"
        })
class MigratorTinyWindowIT {

    @Test
    @DisplayName("субсекундная ширина при старте создаёт несколько партиций точной ширины вокруг текущего момента")
    void given_tinyWindowAndSubsecondWidth_when_migratorStarts_then_fewExactPartitions() {
        List<JdbcProbe.Partition> partitions = JdbcProbe.superuser().partitions("span");

        List<JdbcProbe.Partition> tiny = partitions.stream()
                .filter(partition -> Duration.between(partition.lowerBound(), partition.upperBound())
                        .equals(Duration.ofMillis(500)))
                .toList();
        assertThat(tiny).hasSizeBetween(4, 8);
        Instant minLower = tiny.stream()
                .map(JdbcProbe.Partition::lowerBound)
                .min(Instant::compareTo)
                .orElseThrow();
        Instant maxUpper = tiny.stream()
                .map(JdbcProbe.Partition::upperBound)
                .max(Instant::compareTo)
                .orElseThrow();
        // покрытие непрерывно и накрывает «окно + запас» вокруг момента старта
        assertThat(Duration.between(minLower, maxUpper)).isGreaterThanOrEqualTo(Duration.ofSeconds(2));
        assertThat(maxUpper).isAfter(Instant.now().minusSeconds(5));
        assertThat(tiny)
                .allSatisfy(partition -> assertThat(partition.lowerBound().getNano() % 500_000_000)
                        .isZero());
    }
}
