package ru.aasmc.tracing.collector.persistence;

/**
 * Роль базы данных, под которой работают соединения текущего потока, — так тесты персистентности проверяют
 * модель прав настоящих сервисов: записи и обслуживание партиций под {@code tc_ingester}, чтения под
 * {@code tc_query}. Потоки без роли — фикстуры, пробники — подключаются суперпользователем контейнера. Роль
 * привязана к потоку, поэтому тест, порождающий поток, задаёт её и там.
 */
final class TestRoles {

    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private TestRoles() {}

    static void asIngester() {
        CURRENT.set("tc_ingester");
    }

    static void asQuery() {
        CURRENT.set("tc_query");
    }

    static void clear() {
        CURRENT.remove();
    }

    static String current() {
        return CURRENT.get();
    }
}
