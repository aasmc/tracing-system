# Исправления ревью для закоммиченных фаз 0–3 (без работы фазы 4)

## Цель

Исправить подтверждённые замечания ревью без изменения предусмотренного поведения storage/query/ingest. Сохранить или усилить тесты. Не реализовывать Kafka listeners, REST controllers, scheduling или любую другую работу будущих фаз.

## Подтверждённые замечания и необходимые исправления

1. **`Optional` вне возвращаемых типов.** `tc-domain/.../trace/Span.java` имеет компонент record `Optional<SpanId>`; `tc-domain/.../testmodel/domain/SpanBuilder.java` имеет поле `Optional`. Заменить компонентом record `@Nullable SpanId parentSpanId` (документировать контракт null) и при необходимости отдельным возвращающим accessor `Optional<SpanId> parent()`. Соответственно обновить все callers/assertions и `SpanBuilder`. При необходимости добавить управляемую Boot зависимость `org.jspecify:jspecify` в tc-domain. Добавить проверку ArchUnit в `DomainArchitectureTest`, что domain main code не имеет полей `Optional` или параметров методов. Обновить затронутые сигнатуры/таблицу `agent/design-v2/05-domain-model.md` кратким примечанием отклонения; не оставлять там старый контракт.
2. **Raw JDBC и positional SQL остаются в tests/test-infra.** Отрефакторить `tc-test-infra/.../JdbcProbe.java`, чтобы он владел `NamedParameterJdbcTemplate`; никаких raw `JdbcTemplate`/`JdbcOperations`, никакого API, предоставляющего их, никаких positional binds `Object...`. Использовать named parameters и `Map`/`MapSqlParameterSource`, включая `Map.of()` для statements без параметров. Удалить каждый фактический SQL placeholder `?` и каждый вызов `probe.jdbc()` по reactor. Accessor `dataSource()` допустим для немногих same-connection lock fixtures. Преобразовать конкатенацию SQL в Java text blocks и связывать JSON/key values по имени, а не конкатенацией.
3. **Fixture плана P-14.** `AttributeSearchRepositoryIT` вручную преобразует named SQL через positional `?`, `PREPARE` и raw callbacks. Сначала попробовать стандартный PostgreSQL 18 `EXPLAIN (GENERIC_PLAN, ANALYZE) <repository SQL>` через `NamedParameterJdbcTemplate`, сохраняя assertions для attribute index и executor-time partition pruning. Это должно устранить ручное преобразование placeholders. Если стандартная возможность не может выразить тест, остановиться и сообщить, а не незаметно ослаблять тест.
4. **Внедрение зависимостей.** Удалить всё field/setter injection и `@Value` в TCS v2, включая тесты. Использовать constructor injection; одному конструктору не нужен `@Autowired`. Удалить избыточный `@Autowired` из существующих одиночных конструкторов. В `WireMockIT` внедрить `Environment` и читать существующее issuer property вместо `@Value`.
5. **Логирование.** `KafkaSpanExporter.BatchFailures.logIfAny` преобразует в строку только root cause и теряет stack trace. Вместо этого передавать наиболее конкретную причину последним аргументом SLF4J. Усилить существующий starter test, если он может наблюдать залогированный throwable без введения новой зависимости.
6. **Неизменяемость.** Защитно копировать `configuredSearchableKeys` в `IngestService` (`List.copyOf` или `Set.copyOf`, соответствуя типу поля).

## Обязательные правила

- Прочитать и следовать `agent/orchestration/CONVENTIONS.md` и `CLAUDE.md`; их правила теперь явно покрывают tests и test infrastructure.
- Русские comments/Javadoc, английские identifiers/log/exception messages, text blocks для многострочных строк, никакого raw `JdbcTemplate`, никаких SQL `?`, никакого bare `jdbc.execute`, constructor injection везде.
- Прямые `Connection`/`Statement` могут оставаться только там, где same-connection lock/role/bootstrap fixture действительно нуждается в них; не использовать как общий query API.
- Не изменять базу знаний или файлы orchestration; в этом пакете ими владеет оркестратор.

## Проверка

1. Запустить отдельные тесты для каждого изменённого поведения, затем `mvn spotless:apply` в `tcs-v2`.
2. Запустить `cd tcs-v2 && mvn verify`; он должен быть зелёным со всеми существующими coverage gates.
3. Повторно сканировать весь reactor на `JdbcTemplate`/`JdbcOperations` вне architecture tests, SQL `?`, `@Autowired`, `@Value` и `Optional` fields/parameters/record components. Сообщить любое законное использование API внешней библиотеки отдельно.

## Отчёт

Записать `agent/orchestration/reports/review-0-3.md` по шаблону отчёта и вернуть дословно. Перечислить файлы по замечаниям, точный результат проверки, любой нерешённый пункт и любое изменение поведенческого контракта. Не создавать commit.
