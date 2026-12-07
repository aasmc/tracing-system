package ru.aasmc.tracing.collector.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import ru.aasmc.tracing.collector.persistence.PartitionRepository;
import ru.aasmc.tracing.collector.testmodel.db.TestPartitions;
import ru.aasmc.tracing.testinfra.JdbcProbe;
import ru.aasmc.tracing.testinfra.MutableClock;
import ru.aasmc.tracing.testinfra.TestRoles;

/**
 * Плановое обслуживание с коротким реальным интервалом: цикл выполняет планировщик, а не прямой вызов.
 * Продвижение часов на ширину партиции приводит к созданию новых партиций на следующем тике, а просроченные
 * партиции удаляются. {@code @DirtiesContext} здесь нельзя: закрытие контекста останавливает и пересоздаёт
 * общий контейнер Kafka. Вместо этого после класса часы замораживаются в 2000-01-01: тики двухсекундного
 * планировщика становятся безвредными (граница удаления — 1999 год, покрытие создаётся один раз у начала
 * сетки) и не задевают данные других тестов.
 */
@IngesterIT
@TestPropertySource(
        properties = {
            "tcs.ingest.topic=otlp-traces-m07",
            "spring.kafka.consumer.group-id=tc-ingester-m07",
            "tcs.retention.maintenance-interval=2s"
        })
class SchedulerIT {

    private static final Duration WIDTH = Duration.ofMinutes(10);

    static {
        MessagingITSupport.createTopic("otlp-traces-m07");
    }

    private final JdbcProbe probe = JdbcProbe.superuser();
    private final PartitionRepository partitions;
    private final MutableClock clock;
    private final MeterRegistry registry;
    private final AsyncRoleProbe roleProbe;

    SchedulerIT(PartitionRepository partitions, MutableClock clock, MeterRegistry registry, AsyncRoleProbe roleProbe) {
        this.partitions = partitions;
        this.clock = clock;
        this.registry = registry;
        this.roleProbe = roleProbe;
    }

    @BeforeEach
    void ingesterRole() {
        TestRoles.asIngester();
    }

    @AfterEach
    void clearRoleAndFreezeScheduler() {
        TestRoles.clear();
        // не reset(): двухсекундный планировщик этого контекста жил бы дальше с реальным временем и удалял бы
        // партиции других тестов; замороженное прошлое делает его тики холостыми
        clock.setInstant(Instant.parse("2000-01-01T00:00:00Z"));
    }

    @Test
    @DisplayName("тик планировщика удаляет просроченные партиции, а продвижение часов создаёт новые")
    void given_shortInterval_when_clockAdvances_then_scheduledRunCreatesAndDrops() {
        // t0 выровнен по сетке партиций (10 минут) и отнесён на два часа назад: партиции, созданные
        // стартовым прогоном вокруг реального «сейчас», гарантированно не попадают под границу удаления,
        // поэтому счётчики удалённого детерминированы — ровно две старые партиции на таблицу
        Instant t0 = Instant.ofEpochSecond(Instant.now().getEpochSecond() / 600 * 600)
                .minus(Duration.ofHours(2));
        clock.setInstant(t0);
        // счётчики фиксируются до создания старых партиций: ближайший тик может удалить их раньше замера
        double spanDroppedBefore = droppedCount("span");
        double attributeDroppedBefore = droppedCount("trace_attribute");
        // просроченные партиции: закончились раньше, чем now − окно; ровно две на таблицу
        Instant old = t0.minus(Duration.ofHours(2));
        new TestPartitions(partitions).ensure(old, old.plus(Duration.ofMinutes(20)), WIDTH);

        // ближайший тик (интервал 2 с) удаляет просроченные и покрывает now + запас
        Awaitility.await().atMost(MessagingITSupport.AWAIT).untilAsserted(() -> {
            assertThat(probe.partitions("span"))
                    .noneMatch(partition -> !partition.upperBound().isAfter(t0.minus(Duration.ofHours(1))));
            assertThat(probe.partitions("span"))
                    .anyMatch(partition -> !partition.lowerBound().isAfter(t0)
                            && partition.upperBound().isAfter(t0));
        });

        // обе таблицы учитываются отдельно: ровно две удалённые партиции каждой
        assertThat(droppedCount("span")).isEqualTo(spanDroppedBefore + 2);
        assertThat(droppedCount("trace_attribute")).isEqualTo(attributeDroppedBefore + 2);
        assertThat(registry.find("tcs.partitions.ahead").gauge()).isNotNull();
        assertThat(registry.find("tcs.partitions.ahead").gauge().value()).isPositive();

        // продвижение часов на дату, уникальную для этого теста: база общая, и проверка «максимальное
        // покрытие выросло» недетерминирована — другие тесты оставляют партиции дальше любого срока,
        // достижимого здесь (PartitionMaintainerIT — месяцы 2041 года). Покрытие точки 2043 года может
        // создать только тик этого планировщика после продвижения часов
        Instant advanced = Instant.parse("2043-06-01T12:00:00Z");
        clock.setInstant(advanced);
        Instant coveredPoint = advanced.plus(Duration.ofMinutes(29));
        Awaitility.await()
                .atMost(MessagingITSupport.AWAIT)
                .untilAsserted(() -> assertThat(probe.partitions("span"))
                        .anyMatch(partition -> !partition.lowerBound().isAfter(coveredPoint)
                                && partition.upperBound().isAfter(coveredPoint)));

        // циклы выполняет поток планировщика, и работает он под боевой ролью, а не под суперпользователем
        assertThat(roleProbe.entries())
                .filteredOn(entry -> entry.thread().startsWith("scheduling-"))
                .isNotEmpty()
                .allSatisfy(entry -> {
                    assertThat(entry.currentUser()).isEqualTo("tc_ingester");
                    assertThat(entry.currentRole()).isEqualTo("tc_ingester");
                });
        // обслуживание партиций и важных трейсов работают на разных потоках пула: долгий backfill
        // важных трейсов не задерживает тики партиций на общем однопоточном планировщике
        assertThat(roleProbe.entries().stream()
                        .map(AsyncRoleProbe.Entry::thread)
                        .filter(name -> name.startsWith("scheduling-"))
                        .distinct())
                .as("обслуживание партиций и важных трейсов на разных потоках планировщика")
                .hasSizeGreaterThanOrEqualTo(2);
    }

    private double droppedCount(String table) {
        Counter counter =
                registry.find("tcs.partitions.dropped").tag("table", table).counter();
        return counter == null ? 0.0 : counter.count();
    }
}
