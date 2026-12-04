# 04 — TCS v2: проект хранения (PostgreSQL 18)

**Связанные документы:** [02 Высокоуровневый проект](02-high-level-design.md) · [03 Низкоуровневый проект](03-low-level-design.md) · [08 ER-диаграммы](08-er-diagrams.md) · [проект хранения v1](../design-v1/04-storage-design.md)

Содержание:

1. Почему PostgreSQL 18 (по-прежнему)
2. Принципы хранения
3. Нагрузка
4. DDL (Liquibase, схема `tc`)
5. Кодирование данных: OTLP в строки
6. Путь записи
7. Управление партициями и retention
8. Путь чтения
9. Планирование ёмкости
10. План бенчмарка
11. Конфигурация PostgreSQL
12. Роли и grants
13. Высокая доступность и резервное копирование

---

## 1. Почему PostgreSQL 18 (по-прежнему)

- Это требуемое основное хранилище.
- Один час данных при профиле M — ≈ 76 ГБ в среднем и ≈ 226 ГБ в пиковый час (§9). Это комфортный рабочий набор для одного узла, в отличие от 20 ТБ v1.
- Декларативное range-партиционирование с индексами на партицию превращает retention в `DROP TABLE`, без `DELETE`, раздувания и долга vacuum.
- `INSERT … SELECT FROM unnest(…) ON CONFLICT DO NOTHING` даёт идемпотентные массовые записи одним оператором на таблицу.
- Версия 18 приносит асинхронный ввод-вывод для последовательных и bitmap heap scan, а также B-tree skip scan; обе возможности помогают запросам чтения, но не обязательны.

---

## 2. Принципы хранения

1. **Партиционировать по временной метке записи Kafka** (`received_at`), никогда по `now()` (изменяется при повторном воспроизведении) и никогда по времени начала спана (сдвиг часов производителей, длительные спаны) (02 ADR-03).
2. **Каждый уникальный ключ содержит `received_at`**, поэтому его можно обеспечить на партиционированном родителе, а повторное воспроизведение той же записи конфликтует с существующей строкой.
3. **Retention удаляет партиции.** Никаких `DELETE` для данных спанов.
4. **Индексировать только необходимое запросам:** trace id, span id и `(key, value)` searchable-атрибутов. Никаких GIN по атрибутам спанов.
5. **Хранить resource один раз** (≈ 700 Б) на отдельный resource, а не один раз на спан.
6. **Естественные идентификаторы:** `uuid` для 16-байтового trace id, `bigint` для 8-байтового span id, `bigint` для хеша resource. Генерируемые идентификаторы отсутствуют.
7. **Столбцы упорядочены по выравниванию** (8-байтовые, 16-байтовый `uuid`, 4-байтовые, 2-байтовые, переменной длины), как в v1, поэтому строки не содержат padding.
8. **Никаких жёстко заданных пределов** в CHECK-ограничениях или функциях. Ширина партиции, retention, lock timeout и длина значения поступают из конфигурации. Проверяются только внешние форматы (ненулевые идентификаторы, диапазоны перечислений OTLP).

---

## 3. Нагрузка

| Операция | Частота (профиль M) | Форма |
|---|---|---|
| Вставка спанов | 20 000/с в среднем, 60 000/с на пике | Добавление в новейшие одну или две партиции; ≈ 6–40 операторов/с (один на таблицу на пакет poll на потребителя) |
| Вставка индекса атрибутов | ≈ 5 000 строк/с в среднем, 15 000 на пике | То же |
| Upsert resource | Несколько строк/с | В основном попадания в кэш инжестора |
| Трейс по id | Интерактивно, ≤ 50/с | Поиск по индексу в ≤ 8 партициях |
| Спан по id | ≤ 10/с | Поиск по индексу в ≤ 8 партициях |
| Поиск по атрибутам | ≤ 20/с | Диапазонные проходы индекса + группировка + сводки для ≤ 100 трейсов |
| Обход бизнес-операции | ≤ 10/с | 2–3 раунда × 2 небольших индексных запроса |
| Создание / удаление партиции | Раз в минуту (создание), раз на ширину партиции (удаление) | DDL с коротким lock timeout |

---

## 4. DDL (Liquibase, схема `tc`)

Поскольку v1 никогда не развёртывался, changelog v2 **заменяет** файлы v1 (`001-control-plane-and-dictionaries.sql`, `002-partitioned-data-tables.sql`, `003-seed.sql`). Соглашения сохраняются:

- Форматированные SQL changelog в `tc-schema-changelog`, один файл на тему, включаемые из `db.changelog-master.yaml`.
- Применённые changeset никогда не изменяются; исправления — новые changeset.
- `900-grants.sql` имеет `runOnChange` и всегда является последним include.
- Схема `tc` и login-роли создаются инфраструктурным кодом до запуска migrator.

```yaml
# db.changelog-master.yaml
databaseChangeLog:
  - include: { file: changes/001-data-tables.sql, relativeToChangelogFile: true }
  - include: { file: changes/002-partition-functions.sql, relativeToChangelogFile: true }
  - include: { file: changes/900-grants.sql, relativeToChangelogFile: true }
```

### 4.1 `001-data-tables.sql`

```sql
--liquibase formatted sql

-- Data tables. span and trace_attribute are partitioned by received_at, the Kafka record timestamp, which is the
-- same on every replay of a record. Partitions are created and dropped by tc.ensure_partitions and
-- tc.drop_partitions_ending_before, never by Liquibase. Indexes declared on a parent exist on every partition.

--changeset tc:001-01-resource
-- One row per distinct OTLP resource. Not partitioned: there are a few thousand rows at most.
CREATE TABLE tc.resource (
    resource_hash bigint      NOT NULL,   -- first 8 bytes of SHA-256 over the encoded resource and its schema URL
    first_seen_at timestamptz NOT NULL,
    last_seen_at  timestamptz NOT NULL,   -- latest received_at of a span using it, kept within the refresh interval
    schema_url    text        NULL,
    attributes    jsonb       NOT NULL,
    CONSTRAINT resource_pk PRIMARY KEY (resource_hash)
);
CREATE INDEX resource_last_seen_idx ON tc.resource (last_seen_at);

--changeset tc:001-02-span
CREATE TABLE tc.span (
    received_at      timestamptz NOT NULL,   -- Kafka record timestamp; partition key
    start_time       timestamptz NOT NULL,   -- span start, microseconds (the wire value is cut from nanoseconds)
    span_id          bigint      NOT NULL,
    duration_ns      bigint      NOT NULL,   -- exact: end nanos - start nanos
    parent_span_id   bigint      NULL,       -- NULL for a root span
    resource_hash    bigint      NOT NULL,   -- resource.resource_hash (no foreign key: partitions outlive nothing)
    trace_id         uuid        NOT NULL,
    flags            int         NOT NULL,   -- OTLP Span.flags: W3C trace flags in the low byte, remote-parent bits
    kind             smallint    NOT NULL,   -- OTLP SpanKind 0 UNSPECIFIED … 5 CONSUMER
    status_code      smallint    NOT NULL,   -- 0 UNSET, 1 OK, 2 ERROR
    service_name     text        NOT NULL,   -- resource attribute service.name, copied for summaries
    name             text        NOT NULL,
    scope_name       text        NOT NULL,
    scope_version    text        NULL,
    status_message   text        STORAGE MAIN COMPRESSION lz4 NULL,
    trace_state      text        NULL,
    dropped_counts   jsonb       NULL,       -- only when the producer dropped attributes, events or links
    scope_attributes jsonb       NULL,
    attributes       jsonb       STORAGE MAIN COMPRESSION lz4 NOT NULL DEFAULT '{}'::jsonb,
    events           jsonb       STORAGE MAIN COMPRESSION lz4 NULL,
    links            jsonb       STORAGE MAIN COMPRESSION lz4 NULL,
    -- serves trace-by-id lookups and makes a replayed record insert nothing
    CONSTRAINT span_uk          UNIQUE (trace_id, span_id, received_at),
    CONSTRAINT span_span_id_ck  CHECK (span_id <> 0),
    CONSTRAINT span_duration_ck CHECK (duration_ns >= 0),
    CONSTRAINT span_kind_ck     CHECK (kind BETWEEN 0 AND 5),
    CONSTRAINT span_status_ck   CHECK (status_code BETWEEN 0 AND 2)
) PARTITION BY RANGE (received_at);
CREATE INDEX span_span_id_idx ON tc.span (span_id);

--changeset tc:001-03-trace-attribute
-- Search index: one row per searchable attribute value per span.
CREATE TABLE tc.trace_attribute (
    received_at timestamptz NOT NULL,   -- same as the span's; partition key
    start_time  timestamptz NOT NULL,   -- the span's start, for ordering and time filters
    span_id     bigint      NOT NULL,
    trace_id    uuid        NOT NULL,
    key         text        COLLATE "C" NOT NULL,
    value       text        COLLATE "C" NOT NULL,   -- canonical text form (§5.3); length limited by configuration
    CONSTRAINT trace_attribute_uk UNIQUE (key, value, trace_id, span_id, received_at) INCLUDE (start_time)
) PARTITION BY RANGE (received_at);
CREATE INDEX trace_attribute_trace_idx ON tc.trace_attribute (trace_id, key) INCLUDE (value, span_id, start_time);

--changeset tc:001-04-data-partition
-- Bookkeeping of the partitions created by tc.ensure_partitions, so their bounds are known without parsing
-- pg_class.relpartbound.
CREATE TABLE tc.data_partition (
    lower_bound    timestamptz NOT NULL,
    upper_bound    timestamptz NOT NULL,
    parent_table   text        NOT NULL,
    partition_name text        NOT NULL,
    CONSTRAINT data_partition_pk       PRIMARY KEY (parent_table, lower_bound),
    CONSTRAINT data_partition_name_uk  UNIQUE (partition_name),
    CONSTRAINT data_partition_bound_ck CHECK (upper_bound > lower_bound)
);
```

Примечания:

- `COLLATE "C"` на `key` и `value`: побайтовое сравнение, более компактное и быстрое B-tree, а поиск по равенству не нуждается в лингвистическом порядке.
- Нет внешнего ключа от `span.resource_hash` к `resource`: внешний ключ на пути партиционированной вставки стоит поиск на строку, а путь чтения терпит отсутствующий resource (§7.3).
- `STORAGE MAIN COMPRESSION lz4` сохраняет большие карты атрибутов сжатыми inline вместо TOAST, поэтому чтение трейса редко требует поиска TOAST на спан (сохранено из v1).

### 4.2 `002-partition-functions.sql`

```sql
--liquibase formatted sql

-- Partition maintenance. The functions run with the owner's rights (SECURITY DEFINER), so the ingester role can
-- create and drop partitions without owning the tables. search_path is pinned to prevent object hijacking.

--changeset tc:002-01-ensure-partitions splitStatements:false
CREATE FUNCTION tc.ensure_partitions(p_from timestamptz, p_until timestamptz, p_width interval)
    RETURNS integer
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
    v_parent        text;
    v_lower         timestamptz;
    v_upper         timestamptz;
    v_covered_until timestamptz;
    v_next_lower    timestamptz;
    v_name          text;
    v_created       integer := 0;
BEGIN
    IF p_width <= interval '0' THEN
        RAISE EXCEPTION 'partition width must be positive, got %', p_width;
    END IF;
    FOREACH v_parent IN ARRAY ARRAY['span', 'trace_attribute'] LOOP
        -- forget partitions whose table no longer exists (dropped by hand), so their range is created again
        DELETE FROM tc.data_partition d
        WHERE d.parent_table = v_parent AND to_regclass(format('tc.%I', d.partition_name)) IS NULL;
        v_lower := date_bin(p_width, p_from, timestamptz '2000-01-01 00:00:00+00');
        WHILE v_lower < p_until LOOP
            -- a range already covered (possibly with an older width) is skipped
            SELECT upper_bound INTO v_covered_until FROM tc.data_partition
            WHERE parent_table = v_parent AND lower_bound <= v_lower AND upper_bound > v_lower;
            IF FOUND THEN
                v_lower := v_covered_until;
                CONTINUE;
            END IF;
            -- never overlap the next existing partition
            SELECT min(lower_bound) INTO v_next_lower FROM tc.data_partition
            WHERE parent_table = v_parent AND lower_bound > v_lower;
            v_upper := least(v_lower + p_width, coalesce(v_next_lower, 'infinity'));
            v_name  := format('%s_p%s', v_parent, to_char(v_lower AT TIME ZONE 'UTC', 'YYYYMMDD"t"HH24MISSUS'));
            -- CREATE … PARTITION OF would take ACCESS EXCLUSIVE on the parent and wait behind every reader and open
            -- insert; CREATE + ATTACH takes only SHARE UPDATE EXCLUSIVE, which conflicts with neither.
            -- Partitions are insert-only and short-lived, so autovacuum is off for them.
            EXECUTE format('CREATE TABLE tc.%I (LIKE tc.%I INCLUDING DEFAULTS INCLUDING CONSTRAINTS INCLUDING STORAGE'
                           ' INCLUDING COMPRESSION) WITH (autovacuum_enabled = off)', v_name, v_parent);
            EXECUTE format('ALTER TABLE tc.%I ATTACH PARTITION tc.%I FOR VALUES FROM (%L) TO (%L)',
                           v_parent, v_name, v_lower, v_upper);
            INSERT INTO tc.data_partition (lower_bound, upper_bound, parent_table, partition_name)
            VALUES (v_lower, v_upper, v_parent, v_name);
            v_created := v_created + 1;
            v_lower := v_upper;
        END LOOP;
    END LOOP;
    RETURN v_created;
END
$$;

--changeset tc:002-02-drop-partitions splitStatements:false
CREATE FUNCTION tc.drop_partitions_ending_before(p_bound timestamptz, p_lock_timeout interval)
    RETURNS integer
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
AS $$
DECLARE
    v_partition record;
    v_dropped   integer := 0;
BEGIN
    PERFORM set_config('lock_timeout', (extract(epoch FROM p_lock_timeout) * 1000)::bigint || 'ms', true);
    FOR v_partition IN
        SELECT parent_table, partition_name FROM tc.data_partition
        WHERE upper_bound <= p_bound ORDER BY lower_bound
    LOOP
        EXECUTE format('DROP TABLE IF EXISTS tc.%I', v_partition.partition_name);
        DELETE FROM tc.data_partition WHERE partition_name = v_partition.partition_name;
        v_dropped := v_dropped + 1;
    END LOOP;
    RETURN v_dropped;
END
$$;

--changeset tc:002-03-delete-resources splitStatements:false
CREATE FUNCTION tc.delete_resources_last_seen_before(p_bound timestamptz)
    RETURNS integer
    LANGUAGE sql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
AS $$
    WITH deleted AS (DELETE FROM tc.resource WHERE last_seen_at < p_bound RETURNING 1)
    SELECT count(*)::integer FROM deleted;
$$;

--changeset tc:002-04-analyze-data-tables splitStatements:false
-- Planner statistics for the parents and every partition. A non-owner cannot ANALYZE them: PostgreSQL only warns
-- and skips the table, and MAINTAIN on a parent does not cover its partitions.
CREATE FUNCTION tc.analyze_data_tables()
    RETURNS void
    LANGUAGE plpgsql
    SECURITY DEFINER
    SET search_path = pg_catalog, pg_temp
AS $$
BEGIN
    ANALYZE tc.span, tc.trace_attribute;
END
$$;
```

**Отклонение (spike 0-16 фазы 0).** `tc.analyze_data_tables()` новая. Без неё обновление статистики из §7.4 молча ничего не делает при запуске от `tc_ingester`.

Все интервальные аргументы функций партиций должны быть фиксированным количеством секунд (Java-адаптеры передают `make_interval(secs => …)`); календарные интервалы (месяцы или дни через переход DST в не-UTC-сессии) смещали бы сетку партиций.

### 4.3 `900-grants.sql`

```sql
--changeset tc:900-01-grants runOnChange:true
REVOKE ALL ON SCHEMA tc FROM PUBLIC;
REVOKE EXECUTE ON ALL FUNCTIONS IN SCHEMA tc FROM PUBLIC;
ALTER DEFAULT PRIVILEGES FOR ROLE tc_owner REVOKE EXECUTE ON FUNCTIONS FROM PUBLIC;
GRANT USAGE ON SCHEMA tc TO tc_ingester, tc_query;

-- tc_ingester
GRANT SELECT, INSERT, UPDATE (last_seen_at) ON tc.resource TO tc_ingester;
GRANT INSERT ON tc.span, tc.trace_attribute TO tc_ingester;
GRANT SELECT ON tc.data_partition TO tc_ingester;
GRANT EXECUTE ON FUNCTION tc.ensure_partitions(timestamptz, timestamptz, interval),
                          tc.drop_partitions_ending_before(timestamptz, interval),
                          tc.delete_resources_last_seen_before(timestamptz),
                          tc.analyze_data_tables() TO tc_ingester;

-- tc_query
GRANT SELECT ON tc.resource, tc.span, tc.trace_attribute, tc.data_partition TO tc_query;
```

`INSERT … ON CONFLICT DO NOTHING` требует только `INSERT`. `ON CONFLICT DO UPDATE` на `resource` требует `SELECT` и `UPDATE` на обновляемом столбце.

---

## 5. Кодирование данных: OTLP в строки

### 5.1 Идентификаторы и время

| Поле OTLP | Столбец | Кодирование |
|---|---|---|
| `trace_id` (16 байт) | `trace_id uuid` | 16 байт как UUID (старшие первыми); отображается как 32 шестнадцатеричных символа без дефисов |
| `span_id` (8 байт) | `span_id bigint` | Big-endian знаковый `long` |
| `parent_span_id` (0/8 байт) | `parent_span_id bigint NULL` | NULL, когда пусто |
| `start_time_unix_nano` | `start_time timestamptz` | Усекается до микросекунд в Java (`Instant.truncatedTo(MICROS)`) перед связыванием |
| `end − start` | `duration_ns bigint` | Точно |
| Временная метка записи Kafka (мс) | `received_at timestamptz` | Точно |

Усечение времени начала до микросекунд сохраняет строку компактной и читаемой SQL-функциями времени; порядок соседних спанов, начинающихся в одну микросекунду, разрешается через `span_id`. **Отклонение (spike 0-12 фазы 0):** привязанное значение с наносекундами *округляется* PostgreSQL (`.118456789` → `.118457`), поэтому инжестор явно усекает для получения задокументированного результата.

**Часовой пояс сессии.** Каждое соединение TCS задаёт `SET TIME ZONE 'UTC'` в `connection-init-sql` Hikari. Опция JDBC URL `options=-c TimeZone=UTC` **не** работает: PgJDBC отправляет зону JVM по умолчанию при начале соединения, и она побеждает (spike 0-12). Значения `timestamptz` абсолютны в любом случае; зона сессии важна для текстового представления и любого SQL, выводящего даты или имена из временных меток.

### 5.2 Атрибуты, события, связи

Карты атрибутов (`span.attributes`, `resource.attributes`, `scope_attributes`, атрибуты событий и связей) — JSON-объекты key → value с **родными JSON-типами**:

| `AnyValue` | JSON |
|---|---|
| `string_value` | Строка |
| `bool_value` | `true` / `false` |
| `int_value` | Целое число (jsonb `numeric` точен для int64) |
| `double_value` | Число с дробной частью или экспонентой (`3.0`, не `3`); `NaN` и бесконечности как строки `"NaN"`, `"Infinity"`, `"-Infinity"` |
| `array_value` | Массив |
| `kvlist_value` | `{"$kvlist": {...}}` |
| `bytes_value` | `{"$bytes": "<base64>"}` |

`events`: `[{"time": "<ISO-8601 with nanos>", "name": "…", "attributes": {…}, "dropped": n}]`.
`links`: `[{"traceId": "<hex>", "spanId": "<hex>", "traceState": "…", "attributes": {…}, "dropped": n}]`.
`dropped_counts`: `{"attributes": n, "events": n, "links": n}`, только когда одно значение ненулевое.

**Отклонение (ревью фазы 3).** Значения kvlist помечаются как `{"$kvlist": {...}}` (карты атрибутов верхнего уровня остаются обычными объектами). Метка делает кодирование однозначным: пользовательский kvlist, чей единственный ключ — `$bytes` или `$kvlist`, после записи и чтения остаётся kvlist, а не превращается в bytes или развёрнутую карту; непомеченные объекты, записанные до этого изменения, по-прежнему читаются как kvlist.

**Отклонение (фаза 2).** Объекты link не содержат член `flags`: доменная модель не хранит flags связей, поэтому сохранять нечего. `AnyValue` без установленного поля (`EmptyValue` в 05 §3.3) хранится как JSON `null`; в таблице выше для него нет строки. Обе формы зафиксированы тестами кодировок `tc-persistence`.

Query API отображает их обратно на типизированные `AttributeView` (03 §4.4); `int` и `double` различаются наличием дробной части или экспоненты.

### 5.3 Значения в `trace_attribute`

Атрибут спана индексируется, когда его ключ является searchable для записи (03 §3.7). Его канонический текст:

| Тип | Текст |
|---|---|
| String | Как есть |
| Bool | `true` / `false` |
| Int | Десятичный, без ведущих нулей, `-` для отрицательных |
| Double | Java `Double.toString` (`3.0`, `1.0E-5`) |
| Array | Одна строка на скалярный элемент |
| Kvlist, bytes | Не индексируются |

Query API применяет ту же каноникализацию к поисковому вводу (`attr.attempt=3` ищется как `3`; для double-атрибута пользователь вводит `3.0`). Значения длиннее `tcs.indexing.max-value-length` не индексируются.

### 5.4 Хеш resource

`resource_hash` = первые 8 байт (big-endian) SHA-256 от `Resource.toByteArray()`, за которыми следует schema URL в UTF-8. Для нескольких тысяч различных resource вероятность коллизии ≈ 10⁻¹² (граница дней рождения для 2⁶⁴). Protobuf-сериализация одного resource SDK стабильна между записями, потому что SDK выдаёт атрибуты в фиксированном порядке; если две кодировки одного логического resource различаются, результатом является дублирующая строка, никогда неправильная.

---

## 6. Путь записи

### 6.1 Транзакция на пакет poll

```text
BEGIN
  INSERT INTO tc.resource …   ON CONFLICT (resource_hash) DO UPDATE …   -- only hashes not fresh in the cache
  INSERT INTO tc.span …       ON CONFLICT DO NOTHING
  INSERT INTO tc.trace_attribute … ON CONFLICT DO NOTHING
COMMIT
-- then the listener container commits the Kafka offsets
```

`synchronous_commit = on` (по умолчанию). При асинхронной репликации это ждёт только локального сброса WAL.

### 6.2 Upsert resource

```sql
INSERT INTO tc.resource (resource_hash, first_seen_at, last_seen_at, schema_url, attributes)
SELECT r.hash, r.seen_at, r.seen_at, r.schema_url, r.attributes
FROM unnest(:hashes::bigint[], :seen_at::timestamptz[], :schema_urls::text[], :attributes::jsonb[])
     AS r(hash, seen_at, schema_url, attributes)
ON CONFLICT (resource_hash) DO UPDATE
    SET last_seen_at = EXCLUDED.last_seen_at
    WHERE tc.resource.last_seen_at < EXCLUDED.last_seen_at;
```

`seen_at` — новейший `received_at` спанов resource в пакете. `WHERE` не даёт повторному воспроизведению старых записей сдвигать `last_seen_at` назад и пропускает обновления без изменений.

### 6.3 Вставка спанов

```sql
INSERT INTO tc.span (received_at, start_time, span_id, duration_ns, parent_span_id, resource_hash, trace_id, flags,
                     kind, status_code, service_name, name, scope_name, scope_version, status_message, trace_state,
                     dropped_counts, scope_attributes, attributes, events, links)
SELECT *
FROM unnest(:received_at::timestamptz[], :start_time::timestamptz[], :span_id::bigint[], :duration_ns::bigint[],
            :parent_span_id::bigint[], :resource_hash::bigint[], :trace_id::uuid[], :flags::int[],
            :kind::smallint[], :status_code::smallint[], :service_name::text[], :name::text[],
            :scope_name::text[], :scope_version::text[], :status_message::text[], :trace_state::text[],
            :dropped_counts::jsonb[], :scope_attributes::jsonb[], :attributes::jsonb[], :events::jsonb[],
            :links::jsonb[])
ON CONFLICT DO NOTHING;
```

Массивы связываются с `Connection.createArrayOf`; JSON-столбцы связываются как `text[]` и приводятся к `jsonb[]`. PostgreSQL направляет каждую строку в её партицию. Строка, чей `received_at` не имеет партиции, приводит к сбою оператора с SQLSTATE `23514`; затем инжестор создаёт партиции и повторяет (03 §3.10).

### 6.4 Вставка атрибутов

```sql
INSERT INTO tc.trace_attribute (received_at, start_time, span_id, trace_id, key, value)
SELECT *
FROM unnest(:received_at::timestamptz[], :start_time::timestamptz[], :span_id::bigint[], :trace_id::uuid[],
            :key::text[], :value::text[])
ON CONFLICT DO NOTHING;
```

### 6.5 Почему записи безопасны при повторном воспроизведении

- Повторно воспроизведённая запись имеет тот же `received_at` (временная метка Kafka), trace id и span id, поэтому `span_uk` и `trace_attribute_uk` конфликтуют и ничего не вставляется.
- `resource` — upsert с монотонным `last_seen_at`.
- Отсутствуют счётчики или производные строки, поддерживаемые базой данных (нет `trace_summary`, 02 ADR-04), поэтому повторное воспроизведение не может записать их дважды. Метрики обработки живут вне базы данных и намеренно учитывают зафиксированные попытки доставки (03 §3.11).

---

## 7. Управление партициями и retention

### 7.1 Границы и имена

- Ширина `w` = `tcs.retention.partition-width` (по умолчанию 10 мин); границы выравниваются с `date_bin(w, t, '2000-01-01 UTC')`.
- Имена: `span_p20261128t101000000000`, `trace_attribute_p20261128t101000000000` (нижняя граница, UTC, включая шесть цифр микросекунд).
- После изменения ширины уже покрытые диапазоны сохраняют свои партиции и границы до удаления; новые партиции используют новую ширину и обрезаются там, где перекрыли бы существующую партицию.
- Удалённая вручную таблица партиции обнаруживается (`to_regclass` равен `NULL`), её учётная строка удаляется, а диапазон создаётся снова при следующем вызове (M-05).

### 7.2 Временная шкала (по умолчанию: окно 1 ч, ширина 10 мин, ahead 30 мин, grace 1 мин)

```text
now = 10:47
expiry boundary       = date_bin(10m, now − 1h)          = 09:40   records with received_at < 09:40 are skipped
drop boundary         = min(now − 1h − 1m, expiry boundary) = 09:40   partitions ending ≤ 09:40 are dropped
                                                                     → [09:30, 09:40) dropped; [09:40, 09:50) kept
created up to         = now + 30m                         = 11:17   → partitions up to [11:10, 11:20)
resource delete bound = drop boundary − refresh interval = 09:30
```

Таким образом, спан живёт не менее 60 мин и не более 70 мин (+ grace). Поскольку граница истечения лежит на конце или после конца каждой удаляемой партиции (09:40 ≥ 09:40), инжестор никогда не вставляет в партицию, которую maintainer собирается удалить (05 §3.5).

### 7.3 Очистка resource

Инжестор снова выполняет upsert resource всякий раз, когда `received_at` его спанов сдвинулся более чем на `resource-refresh-interval` (по умолчанию 10 мин) после сохранённого `last_seen_at` (03 §3.8). Поэтому resource каждого живого спана имеет `last_seen_at > span.received_at − refresh interval`. Удаление resource с `last_seen_at < drop boundary − refresh interval` удаляет только resource, все спаны которых находятся в удалённых партициях. Представление трейса использует поиск в стиле `LEFT JOIN`, поэтому отсутствующий resource (например, после ручной очистки) деградирует до «resource unavailable», а не к сбою.

### 7.4 Vacuum

Партиции только для вставки и удаляются в течение ≈ 70 мин, поэтому autovacuum отключён на партицию: он только перечитывал бы свежезаписанные страницы. Два последствия обрабатываются явно:

- **Visibility map / index-only scans.** Без vacuum index-only scans на `trace_attribute` должны посещать heap. Принято: heap-страницы горячи в кэше. Если бенчмарк покажет выигрыш, maintainer может выполнить `VACUUM (FREEZE false)` для каждой партиции один раз после прекращения записей.
- **Статистика.** Auto-analyze отключён вместе с autovacuum, поэтому у планировщика есть статистика только от явных запусков. Maintainer вызывает `tc.analyze_data_tables()` после каждого drop, то есть раз на ширину партиции; он анализирует родителей и каждую партицию (дёшево: sampling).
- **Зацикливание transaction id** не является проблемой: ни одна строка не живёт дольше ≈ 70 мин.
- `tc.resource` сохраняет autovacuum включённым (получает update и delete).

### 7.5 Блокировки

**Создание** партиции с `CREATE TABLE … PARTITION OF` берёт `ACCESS EXCLUSIVE` на родителя, поэтому ждало бы за любым читателем или открытой транзакцией вставки и ставило бы все более поздние вставки в очередь за собой. Поэтому `tc.ensure_partitions` создаёт отдельную таблицу, а затем выполняет `ATTACH PARTITION`, который берёт только `SHARE UPDATE EXCLUSIVE` на родителя и не конфликтует ни с чтениями, ни со вставками; attach строит индексы родителя на пустой таблице и проверяет границу её проходом, оба мгновенно (spike 0-13 фазы 0).

`DROP TABLE` партиции берёт блокировку `ACCESS EXCLUSIVE` на партиции и родителе, удерживаемую до фиксации вызывающей транзакции (spike 0-13: оба родителя остаются заблокированными, когда один вызов удаляет партиции обоих). Длительный запрос на родителе блокировал бы его и ставил более поздние вставки в очередь. Меры снижения:

- `p_lock_timeout` (по умолчанию 2 с, `tcs.retention.drop-lock-timeout`): drop прекращает попытку, а следующий запуск (через 1 мин) повторяет. Тайм-аут задаётся `set_config(…, true)`, поэтому действует до конца вызывающей транзакции; maintainer выполняет drop в собственной транзакции (03 §3.10).
- Открытая транзакция вставки также блокирует drop (`ROW EXCLUSIVE` конфликтует с `ACCESS EXCLUSIVE`); пакеты инжестора коротки, поэтому drop обычно получает блокировку в пределах тайм-аута.
- Операторы запросов ограничены `statement_timeout` (5 с).
- `DETACH PARTITION … CONCURRENTLY` избегал бы блокировки родителя, но не может выполняться внутри функции или блока транзакции; это запасной вариант, если ожидания блокировки проявятся в бенчмарке, ценой запуска обслуживания от роли владельца вне транзакции.

**Отклонение (метрики фазы 4).** SQL-функция drop возвращает один общий итог, но `tcs.partitions.dropped` помечается по таблице. Поэтому `PartitionRepository.countEndingBefore(bound)` подсчитывает кандидатов на родителя в той же транзакции с advisory lock непосредственно перед `dropEndingBefore`; maintainer увеличивает каждый помеченный счётчик только после фиксации этой транзакции. Живой gauge `tcs.partitions.ahead` использует `coveredUntil()` и ограничивает исчерпанное/отсутствующее/ошибочное покрытие нулём.

### 7.6 pg_partman как альтернатива

`pg_partman` 5.x мог бы создавать и удалять партиции с `partition_by` time и `retention`. Не выбран: функции партиций выше проще тестировать с Testcontainers, не требуют расширения и сохраняют ширину и окно в конфигурации приложения.

---

## 8. Путь чтения

Все чтения выполняются на реплике (02 ADR-09) с `SET LOCAL statement_timeout`.

### 8.1 Трейс по id

```sql
SELECT received_at, start_time, span_id, duration_ns, parent_span_id, resource_hash, flags, kind, status_code,
       service_name, name, scope_name, scope_version, status_message, trace_state, dropped_counts,
       scope_attributes, attributes, events, links
FROM tc.span
WHERE trace_id = :trace_id
ORDER BY start_time, (span_id < 0), span_id
LIMIT :max_spans_plus_one;

SELECT resource_hash, schema_url, attributes FROM tc.resource WHERE resource_hash = ANY(:hashes);
```

План: `Append` одного `Index Scan using span_p…_trace_id_span_id_received_at_key` на партицию (≤ 8), каждый возвращает только строки этого трейса.

### 8.2 Спан по id

```sql
SELECT trace_id, name, service_name, start_time
FROM tc.span
WHERE span_id = :span_id
ORDER BY start_time DESC
LIMIT :max_matches;
```

### 8.3 Поиск по атрибутам

```sql
WITH criteria(key, value) AS (
    SELECT * FROM unnest(:keys::text[], :values::text[])
), matches AS (
    SELECT a.trace_id
    FROM tc.trace_attribute a
    JOIN criteria c ON c.key = a.key AND c.value = a.value
    WHERE a.received_at >= :received_from          -- :from − clock skew allowance; prunes partitions
      AND a.start_time  >= :from
      AND a.start_time  <  :to
    GROUP BY a.trace_id
    HAVING count(DISTINCT (a.key, a.value)) = :criteria_count
)
SELECT trace_id
FROM matches
WHERE trace_id < :cursor_trace_id   -- omitted on the first page
ORDER BY trace_id DESC
LIMIT :limit_plus_one;
```

- `received_at ≥ start_time` выполняется для каждого спана (спан экспортируется после завершения), с точностью до сдвига часов между производителем и брокером; поэтому `received_from = from − tcs.query.clock-skew-allowance`.
- Каждый критерий — диапазонный проход индекса `trace_attribute_uk` (префикс `key`, `value`) на партицию; `start_time` поступает из столбца `INCLUDE`.

**Отклонение (ревью фазы 3).** Страницы упорядочены только по `trace_id DESC`, а cursor — последний trace id (base64url его 32 шестнадцатеричных символов). Прежний ключ `(matched_at, trace_id)` был изменяемым: поздний спан уменьшает самое раннее совпадающее начало трейса, перемещая его через cursor, поэтому страницы дублировали или теряли трейсы. Порядок id неизменен; `min(start_time)` удалён из запроса, потому что больше никто его не потребляет.

### 8.4 Сводки страницы трейсов

```sql
SELECT trace_id,
       count(*)                                                        AS span_count,
       count(*) FILTER (WHERE status_code = 2)                          AS error_count,
       min(start_time)                                                  AS start_time,
       max(start_time + make_interval(secs => duration_ns / 1e9))       AS end_time,
       array_agg(DISTINCT service_name ORDER BY service_name)           AS service_names,
       bool_or(parent_span_id IS NULL)                                  AS root_span_found,
       (array_agg(service_name ORDER BY parent_span_id IS NOT NULL, start_time, (span_id < 0), span_id))[1] AS root_service_name,
       (array_agg(name         ORDER BY parent_span_id IS NOT NULL, start_time, (span_id < 0), span_id))[1] AS root_span_name
FROM tc.span
WHERE trace_id = ANY(:trace_ids)
GROUP BY trace_id;
```

`parent_span_id IS NOT NULL` сортирует `false` первым, поэтому самый ранний спан без родителя является root; для частичного трейса используется самый ранний спан.

**Отклонение (фаза 2).** Ничьи по `start_time` разрешаются span id в **беззнаковом** порядке — `(span_id < 0), span_id` выражает его для знакового `bigint` — тот же порядок, что `SpanId.compareTo` в домене (05 §4.1), поэтому сводки SQL и домена согласуются. Запрос трейса по id (§8.1) упорядочивает так же.

### 8.5 Searchable-ключи, встреченные в окне (skip scan)

```sql
WITH RECURSIVE seen(key) AS (
    (SELECT key FROM tc.trace_attribute ORDER BY key LIMIT 1)
    UNION ALL
    SELECT (SELECT a.key FROM tc.trace_attribute a WHERE a.key > s.key ORDER BY a.key LIMIT 1)
    FROM seen s
    WHERE s.key IS NOT NULL
)
SELECT key FROM seen WHERE key IS NOT NULL;
```

Каждый шаг — `Merge Append` из ≤ 8 обращений к индексу; при нескольких десятках ключей запрос занимает миллисекунды.

### 8.6 Обход бизнес-операции

Запрос 1 — трейсы, содержащие любое из значений frontier:

```sql
SELECT DISTINCT a.trace_id
FROM tc.trace_attribute a
JOIN unnest(:keys::text[], :values::text[]) AS v(key, value) ON v.key = a.key AND v.value = a.value
LIMIT :limit;
```

Запрос 2 — значения ключей определения на новых трейсах:

```sql
SELECT trace_id, span_id, key, value, start_time
FROM tc.trace_attribute
WHERE trace_id = ANY(:trace_ids)
  AND key = ANY(:definition_keys);
```

Запрос 2 — проход в стиле index-only по `trace_attribute_trace_idx` (`trace_id, key` + включённые столбцы). Пример IdP выполняет 3 раунда = 5 запросов плюс один сводный запрос.

---

## 9. Планирование ёмкости

Все значения — **предположения** для бенчмарка (§10).

### 9.1 Входные данные

| Вход | Значение | Источник |
|---|---|---|
| Спанов/с | 20 000 в среднем, 60 000 на пике | 02 §2.4, профиль M |
| Спанов на трейс | 20 | A1 |
| Searchable-значений на трейс | 5 | A4 |
| Окно на диске | 70 мин (60 мин + одна партиция) | §7.2 |
| Атрибуты спана | ≈ 10 на спан, ≈ 450 Б как jsonb | Измерить |

### 9.2 Байтов на строку

**`span`**

| Часть | Байтов |
|---|---|
| Заголовок tuple + битовая карта null | 28 |
| Фиксированные столбцы (`received_at`, `start_time`, `span_id`, `duration_ns`, `parent_span_id`, `resource_hash` = 48; `trace_id` 16; `flags` 4; `kind`, `status_code` 4) | 72 |
| `service_name`, `name`, `scope_name`, `scope_version` (≈ 20 + 25 + 35 + 8 + заголовки) | 92 |
| `attributes` jsonb (10 ключей) | 460 |
| `events`, `links`, `status_message`, остальные (в среднем; в основном NULL) | 50 |
| Line pointer | 4 |
| **Heap** (с ≈ 5 % потерь заполнения страницы) | **≈ 740** |
| `span_uk` (`uuid`, `bigint`, `timestamptz` = 32 + 8 заголовок tuple + 4 line pointer, ≈ 70 % заполнения из-за случайных trace id) | ≈ 63 |
| `span_span_id_idx` (8 + 8 + 4, ≈ 70 % заполнения) | ≈ 29 |
| **Всего на спан** | **≈ 830** |

**`trace_attribute`**

| Часть | Байтов |
|---|---|
| Строка heap (заголовок 28, `received_at`, `start_time`, `span_id` 24, `trace_id` 16, key ≈ 16, value ≈ 21, line pointer 4) | ≈ 110 |
| `trace_attribute_uk` включая `start_time` (запись ≈ 85 Б, заполнение 70 %) | ≈ 120 |
| `trace_attribute_trace_idx` включая включённые столбцы (запись ≈ 65 Б, заполнение ≈ 90 %: trace id поступают группами) | ≈ 35 |
| **Всего на строку** | **≈ 265** |

### 9.3 Диск

| Элемент | Средний час | Пиковый час |
|---|---|---|
| Спанов на диске (70 мин) | 84 млн | 252 млн |
| `span` | 70 ГБ | 209 ГБ |
| Строк `trace_attribute` | 21 млн | 63 млн |
| `trace_attribute` | 5,6 ГБ | 17 ГБ |
| `resource`, `data_partition` | < 0,1 ГБ | < 0,1 ГБ |
| **Данные** | **≈ 76 ГБ** | **≈ 226 ГБ** |
| `pg_wal` (`max_wal_size` 32 ГБ + запас на отставание реплики / archiver) | 64 ГБ | 64 ГБ |
| Temp, autovacuum каталогов, запас | 50 ГБ | 50 ГБ |
| **Всего** | ≈ 190 ГБ | ≈ 340 ГБ |

**Рекомендация: 1 ТБ NVMe на узел** для профиля M. Это покрывает пик с ≈ 3-кратным запасом, окно в 2 раза длиннее по запросу бизнеса и сервисы с большим количеством атрибутов, которые превысят предположения.

| Профиль | Пиковые данные | Рекомендуемый диск |
|---|---|---|
| S | ≈ 23 ГБ | 200 ГБ |
| M | ≈ 226 ГБ | 1 ТБ |
| L | ≈ 1,13 ТБ | 3 ТБ и подтвердить скорость записи (§10) |

### 9.4 Пропускная способность записи и WAL

- WAL на спан ≈ строка (740) + 2 записи индекса (≈ 100) + накладные расходы записи (≈ 60) ≈ 0,9 КБ, × 1,5 на образы полных страниц после checkpoints ≈ 1,35 КБ.
- Профиль M: ≈ 27 МБ/с в среднем, ≈ 80 МБ/с на пике, ≈ 2,3 ТБ/день WAL. WAL не архивируется (§13), поэтому это показатель пропускной способности диска и репликации, а не хранения.
- Записи heap + index ≈ 70 МБ/с на пике; NVMe легко справляется. Реальный предел — CPU на строку для разбора массивов и обслуживания индексов (§9.6).

### 9.5 Память

- Рабочий набор — новейшие одна или две партиции для записи (≈ 2 × 20 ГБ на пике) плюс страницы индексов всего окна для чтения (≈ 30 ГБ на пике).
- `shared_buffers` = 16 ГБ, page cache ОС ≈ 40 ГБ на узле 64 ГБ: индексы окна и горячий heap остаются в памяти.
- `work_mem` = 32 МБ (группировка в §8.3 и §8.4), `maintenance_work_mem` = 1 ГБ.

### 9.6 CPU (предположение, подлежит измерению)

- Массовый `INSERT … unnest` с двумя индексами на таблицу: предположим ≈ 15 мкс CPU на строку спана и ≈ 6 мкс на строку атрибута на современном ядре. При 60 000 спанов/с + 15 000 строк атрибутов/с это ≈ 1 ядро времени backend плюс запись WAL, контрольные суммы и отправитель репликации.
- Чтения: небольшие.
- Рекомендация: 16 vCPU на узел, что оставляет запас для 24 параллельных соединений приёма на пике и нагрузки запросов.

### 9.7 Соединения

| Клиент | Пул на pod | Pod | Всего |
|---|---|---|---|
| `tc-ingester` | `concurrency` (8) + 2 | 3 | 30 |
| `tc-query-api` | 10 | 2 | 20 (на реплике) |
| `tc-schema-migrator` | 2 | 1 | 2 |

`max_connections = 200`. PgBouncer при таком размере не нужен.

### 9.8 Топик Kafka

- Передаваемых байтов на трейс ≈ 20 × 450 Б + 3,5 записи × (700 Б resource + ≈ 100 Б framing и заголовков) ≈ 11,8 КБ.
- Профиль M: 1 000 трейсов/с × 11,8 КБ ≈ 11,8 МБ/с ≈ 1,0 ТБ/день без сжатия; zstd ≈ 4× (A3) → ≈ 255 ГБ/день; × RF 3 ≈ 765 ГБ/день на кластер.
- При retention 6 ч: ≈ 190 ГБ на кластер.

---

## 10. План бенчмарка

| № | Вопрос | Метод | Успех |
|---|---|---|---|
| B1 | Байтов на спан и на строку атрибута | Принять 10 млн спанов демонстрационного трафика IdP; `pg_total_relation_size` на партицию | В пределах ± 30 % от §9.2, иначе пересчитать размер |
| B2 | Устойчивая скорость приёма одного primary | Повторно воспроизвести записанный топик с возрастающей скоростью с 24 потребителями | ≥ 60 000 спанов/с в течение 2 ч, p95 пакета < 2 с, стабильный lag |
| B3 | `unnest` против `COPY` во временную таблицу | Те же данные, оба writer | Перейти на `COPY`, только если > 25 % быстрее на пике |
| B4 | Drop под нагрузкой | Drop каждые 10 мин во время B2 с интерактивными запросами | Нет ожидания блокировки > 2 с на вставках; нет двух неудачных drop подряд |
| B5 | Задержка запроса | Трейс по id, спан по id, поиск с 1 и 2 критериями, обход IdP, во время B2 | NFR-05 |
| B6 | Autovacuum выключен | Сравнить обращения index-only scan к heap и p95 запросов с `VACUUM` на партицию после закрытия и без него | Решить §7.4 |
| B7 | Потеря данных при переключении | Завершить primary во время B2; сравнить смещения Kafka со строками | Потерянное окно ≤ отставания репликации |

---

## 11. Конфигурация PostgreSQL (профиль M, primary и реплика)

```ini
# memory
shared_buffers = 16GB
effective_cache_size = 44GB
work_mem = 32MB
maintenance_work_mem = 1GB

# WAL and checkpoints
wal_level = replica
wal_compression = zstd
max_wal_size = 32GB
min_wal_size = 4GB
checkpoint_timeout = 15min
checkpoint_completion_target = 0.9
synchronous_commit = on
archive_mode = off                 # no PITR for one-hour data (§13)

# parallelism and I/O
max_worker_processes = 16
max_parallel_workers = 8
max_parallel_workers_per_gather = 2
io_method = worker                 # PostgreSQL 18 asynchronous I/O
effective_io_concurrency = 200
random_page_cost = 1.1

# connections and timeouts
max_connections = 200
idle_in_transaction_session_timeout = 60s

# replication
max_wal_senders = 5
hot_standby = on
hot_standby_feedback = off         # replica queries must not hold back cleanup; they are short anyway
max_standby_streaming_delay = 10s

# autovacuum (data partitions disable it per table)
autovacuum_naptime = 30s
```

---

## 12. Роли и grants

| Роль | Login | Член | Назначение |
|---|---|---|---|
| `tc_owner` | Нет | — | Владеет схемой `tc`, таблицами и функциями |
| `tc_migrator` | Да | `tc_owner` | Запускает Liquibase |
| `tc_ingester` | Да | — | Вставляет данные, выполняет функции партиций |
| `tc_query` | Да | — | Читает |

Grants приведены в §4.3. Роли и пароли создаются инфраструктурным кодом (как в v1; начальная загрузка тестов `iac-bootstrap.sql` в `tc-test-infra` больше не создаёт роли v1 `tc_maintenance`, `tc_enricher`, `tc_admin`).

---

## 13. Высокая доступность и резервное копирование

- **Топология:** Patroni с одним primary и одной асинхронной streaming-репликой в другой зоне доступности. Query API читает из реплики.
- **Переключение:** автоматическое (Patroni). Инжестор переподключается через сервис, управляемый Patroni; незафиксированные пакеты повторяются из Kafka.
- **Потеря данных при переключении:** ещё не переданные транзакции теряются, хотя их смещения зафиксированы (02 §11.1). Граница: отставание репликации, оповещение при 10 с. Переключиться на `synchronous_commit = remote_write` с синхронной standby, если это неприемлемо (≈ 1 мс дополнительно на фиксацию пакета).
- **Резервное копирование:** отсутствует для данных. Резервная копия диагностических данных за один час к моменту использования была бы старше данных, которые она восстанавливает. Восстановление потерянного кластера = запустить migrator на новом кластере и сбросить группу потребителей на `now − window` (`kafka-consumer-groups --reset-offsets --to-datetime`), что повторно загружает последний час из Kafka.
- **Схема:** находится в changelog; migrator воссоздаёт её.
