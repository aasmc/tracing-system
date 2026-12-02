package ru.aasmc.tracing.collector.testmodel.ingest;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.jspecify.annotations.Nullable;
import ru.aasmc.tracing.collector.ingest.decode.RejectionReason;
import ru.aasmc.tracing.collector.ingest.kafka.DeadLetterPublisher;

/**
 * Рукописная замена мёртвой очереди для тестов без брокера: запоминает каждую публикацию, а по команде падает,
 * как упавший брокер. Сбрасывается перед каждым тестом, разделяющим контекст.
 */
public final class RecordingDeadLetterPublisher implements DeadLetterPublisher {

    /** Одна запомненная публикация. */
    public record Published(
            ConsumerRecord<String, byte[]> record,
            RejectionReason reason,
            @Nullable String detail) {

        public Published {
            Objects.requireNonNull(record, "record");
            Objects.requireNonNull(reason, "reason");
        }
    }

    private final List<Published> published = new ArrayList<>();
    private @Nullable RuntimeException failure;

    @Override
    public void publish(ConsumerRecord<String, byte[]> record, RejectionReason reason, @Nullable String detail) {
        if (failure != null) {
            throw failure;
        }
        published.add(new Published(record, reason, detail));
    }

    /** Опубликованное к этому моменту, в порядке публикации. */
    public List<Published> published() {
        return List.copyOf(published);
    }

    /** Со следующей публикации бросать это исключение — имитация недоступной мёртвой очереди. */
    public void failWith(RuntimeException exception) {
        failure = exception;
    }

    /** Забывает публикации и режим отказа. */
    public void reset() {
        published.clear();
        failure = null;
    }
}
