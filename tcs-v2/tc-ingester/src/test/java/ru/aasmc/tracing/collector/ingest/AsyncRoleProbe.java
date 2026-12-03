package ru.aasmc.tracing.collector.ingest;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/**
 * Тестовый наблюдатель роли базы на асинхронных путях: декораторы писателя спанов и репозитория партиций
 * записывают сюда {@code current_user}/{@code current_role} и имя потока в момент реальной работы слушателя
 * Kafka и планировщика. Так тесты проверяют, что фоновые потоки работают под боевой ролью {@code tc_ingester},
 * а не под суперпользователем контейнера.
 */
class AsyncRoleProbe {

    private final List<Entry> entries = new CopyOnWriteArrayList<>();

    void recordCurrent(NamedParameterJdbcTemplate jdbc) {
        jdbc.query("SELECT current_user, current_role", Map.of(), resultSet -> {
            if (resultSet.next()) {
                entries.add(
                        new Entry(Thread.currentThread().getName(), resultSet.getString(1), resultSet.getString(2)));
            }
            return null;
        });
    }

    List<Entry> entries() {
        return List.copyOf(entries);
    }

    record Entry(String thread, String currentUser, String currentRole) {}
}
