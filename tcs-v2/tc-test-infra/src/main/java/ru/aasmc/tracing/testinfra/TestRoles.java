package ru.aasmc.tracing.testinfra;

/**
 * Роль базы данных, под которой работают соединения текущего потока, — так интеграционные тесты любого модуля
 * проверяют модель прав настоящих сервисов: записи и обслуживание партиций под {@code tc_ingester}, чтения под
 * {@code tc_query}. Потоки без роли — фикстуры, пробники — подключаются суперпользователем контейнера. Роль
 * привязана к потоку, поэтому тест, порождающий поток, задаёт её и там. Соединения переключает
 * {@link RoleSwitchingDataSource}.
 */
public final class TestRoles {

    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private TestRoles() {}

    public static void asIngester() {
        CURRENT.set("tc_ingester");
    }

    public static void asQuery() {
        CURRENT.set("tc_query");
    }

    public static void clear() {
        CURRENT.remove();
    }

    public static String current() {
        return CURRENT.get();
    }
}
