package ru.aasmc.tracing.collector.ingest;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import ru.aasmc.tracing.collector.domain.retention.RetentionWindow;

/**
 * Настройки ingester'а: приём, индексирование и хранение. Все пределы живут здесь, а не в коде или CHECK-
 * ограничениях; значения по умолчанию заданы в {@code application.yaml}.
 *
 * @param ingest приём записей и мёртвая очередь
 * @param indexing что и как индексировать для поиска
 * @param retention окно хранения и обслуживание партиций
 */
@ConfigurationProperties("tcs")
public record IngesterProperties(Ingest ingest, Indexing indexing, Retention retention, Important important) {

    public IngesterProperties {
        Objects.requireNonNull(ingest, "ingest");
        Objects.requireNonNull(indexing, "indexing");
        Objects.requireNonNull(retention, "retention");
        Objects.requireNonNull(important, "important");
    }

    /** Окно хранения как доменный объект с его инвариантами. */
    public RetentionWindow retentionWindow() {
        return new RetentionWindow(
                retention.window(),
                retention.partitionWidth(),
                retention.partitionsAhead(),
                retention.dropGrace(),
                ingest.futureTimestampTolerance());
    }

    /**
     * Приём записей.
     *
     * @param topic потребляемый топик
     * @param deadLetterTopic мёртвая очередь для отклонённых записей
     * @param deadLetterSendTimeout наибольшее ожидание подтверждения мёртвой записи; по таймауту пакет падает и
     *     повторяется
     * @param retryMaxInterval наибольшая пауза между повторами пакета при сбоях инфраструктуры
     * @param futureTimestampTolerance насколько метка записи может опережать текущее время, прежде чем запись
     *     сочтётся отравленной
     */
    public record Ingest(
            String topic,
            String deadLetterTopic,
            Duration deadLetterSendTimeout,
            Duration retryMaxInterval,
            Duration futureTimestampTolerance) {

        public Ingest {
            Objects.requireNonNull(topic, "topic");
            Objects.requireNonNull(deadLetterTopic, "deadLetterTopic");
            Objects.requireNonNull(deadLetterSendTimeout, "deadLetterSendTimeout");
            Objects.requireNonNull(retryMaxInterval, "retryMaxInterval");
            Objects.requireNonNull(futureTimestampTolerance, "futureTimestampTolerance");
            if (deadLetterSendTimeout.isZero()
                    || deadLetterSendTimeout.isNegative()
                    || retryMaxInterval.isZero()
                    || retryMaxInterval.isNegative()) {
                throw new IllegalArgumentException("ingest durations must be positive");
            }
            // оба значения уходят в Kafka/BackOff в миллисекундах: меньшая положительная настройка стала бы
            // нулём — немедленным отказом публикации мёртвой записи и горячим циклом повторов пакета
            if (deadLetterSendTimeout.toMillis() < 1) {
                throw new IllegalArgumentException(
                        "deadLetterSendTimeout must be at least 1 ms, got " + deadLetterSendTimeout);
            }
            if (retryMaxInterval.toMillis() < 1) {
                throw new IllegalArgumentException("retryMaxInterval must be at least 1 ms, got " + retryMaxInterval);
            }
        }
    }

    /**
     * Индексирование атрибутов.
     *
     * @param additionalKeys ключи, индексируемые для всех записей независимо от заголовков продюсера
     * @param maxValueLength наибольшая длина канонической формы значения, которая ещё индексируется
     * @param maxValuesPerSpan наибольшее число индексируемых значений одного спана
     */
    public record Indexing(List<String> additionalKeys, int maxValueLength, int maxValuesPerSpan) {

        public Indexing {
            Objects.requireNonNull(additionalKeys, "additionalKeys");
            additionalKeys = List.copyOf(additionalKeys);
            if (maxValueLength <= 0 || maxValuesPerSpan <= 0) {
                throw new IllegalArgumentException("indexing limits must be positive");
            }
        }
    }

    /**
     * Хранение и обслуживание партиций.
     *
     * @param window как долго хранятся спаны, от времени приёма
     * @param partitionWidth временной размер одной партиции
     * @param partitionsAhead насколько вперёд создаются партиции
     * @param dropGrace запас после окна, прежде чем партицию можно удалить
     * @param dropLockTimeout наибольшее ожидание блокировки при удалении партиции
     * @param maintenanceInterval период обслуживания партиций
     * @param resourceRefreshInterval как часто ресурс переписывается, пока его спаны идут
     */
    public record Retention(
            Duration window,
            Duration partitionWidth,
            Duration partitionsAhead,
            Duration dropGrace,
            Duration dropLockTimeout,
            Duration maintenanceInterval,
            Duration resourceRefreshInterval) {

        public Retention {
            Objects.requireNonNull(window, "window");
            Objects.requireNonNull(partitionWidth, "partitionWidth");
            Objects.requireNonNull(partitionsAhead, "partitionsAhead");
            Objects.requireNonNull(dropGrace, "dropGrace");
            Objects.requireNonNull(dropLockTimeout, "dropLockTimeout");
            Objects.requireNonNull(maintenanceInterval, "maintenanceInterval");
            Objects.requireNonNull(resourceRefreshInterval, "resourceRefreshInterval");
            if (dropLockTimeout.isZero()
                    || dropLockTimeout.isNegative()
                    || maintenanceInterval.isZero()
                    || maintenanceInterval.isNegative()
                    || resourceRefreshInterval.isZero()
                    || resourceRefreshInterval.isNegative()) {
                throw new IllegalArgumentException("retention durations must be positive");
            }
            // PostgreSQL хранит lock_timeout в миллисекундах: меньшая положительная настройка стала бы нулём
            if (dropLockTimeout.toMillis() < 1) {
                throw new IllegalArgumentException("dropLockTimeout must be at least 1 ms, got " + dropLockTimeout);
            }
        }
    }

    /**
     * Обслуживание долговременного хранилища важных трейсов.
     *
     * @param backfillBatchSize наибольшее число трейсов одной страницы backfill за тик обслуживания
     * @param cleanupBatchSize наибольшее число истёкших трейсов и осиротевших ресурсов за один шаг очистки
     */
    public record Important(int backfillBatchSize, int cleanupBatchSize) {

        public Important {
            if (backfillBatchSize <= 0 || cleanupBatchSize <= 0) {
                throw new IllegalArgumentException("important batch sizes must be positive");
            }
        }
    }
}
