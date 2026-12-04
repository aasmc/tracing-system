# Задание 4-review-fix-2 — закрытие замечаний повторного ревью фазы 4

## Необходимые изменения

1. Удалить `PartitionMaintainerAheadTest`, `StartupPartitionMaintenanceTest` и их отдельный `StubPartitionRepository`. Не создавать заменяющие plain `*Test` classes вне tc-domain.
2. Перенести все четыре состояния gauge в существующее покрытие full-context `*IT` с реальными production beans/Testcontainers: future coverage, exhausted coverage (0), отсутствие partitions (0), DB unavailable (0 без сбоя scrape). `PartitionMaintainerIT` и `PostgresOutageIT` — естественные места; сохранить изоляцию suite и всегда возобновлять PostgreSQL.
3. Перенести покрытие startup-failure в full-context `StartupIT`. Использовать реальный `StartupPartitionMaintenance` и failing maintenance test double/configuration, запущенные в дочернем Spring Boot application context, если основной test context должен оставаться healthy. Доказать, что later-phase listener stand-in на реальной фазе Kafka container (или реальный listener container) никогда не запускается после выброса maintenance. Никакого same-phase stand-in и никакого plain `AnnotationConfigApplicationContext` test class.
4. Сохранить существующее доказательство нормального запуска `StartupOrderObserver` и все производственные исправления. Изменения производственного поведения не ожидаются.
5. Русские comments/DisplayName, named JDBC, ограниченные waits и полная очистка child-context. Никаких MockitoBean, никаких новых исключений из принятых соглашений.

## Проверка/отчёт

- Отдельные `StartupIT`, gauge/outage ITs, `mvn spotless:apply`, полный `cd tcs-v2 && mvn verify`.
- Записать `agent/orchestration/reports/4-review-fix-2.md` с точными итогами тестов и доказательствами реального порядка Kafka phase/failure. Вернуть дословно.
- Не запускать 10-times gate, не создавать commit, не изменять базу знаний и не начинать фазу 5. Оркестратор повторно запустит gate на этом финальном diff.
