--liquibase formatted sql

-- Таблицы данных. span и trace_attribute секционированы по received_at — метке записи Kafka, которая одинакова
-- при каждом повторном чтении записи. Партиции создаются и удаляются функциями tc.ensure_partitions и
-- tc.drop_partitions_ending_before, а не Liquibase. Индексы, объявленные на родителе, есть на каждой партиции.

--changeset tc:001-01-resource
-- По одной строке на различный OTLP-ресурс. Не секционирована: строк здесь максимум несколько тысяч.
CREATE TABLE tc.resource (
    resource_hash bigint      NOT NULL,   -- первые 8 байт SHA-256 от закодированного ресурса и его schema URL
    first_seen_at timestamptz NOT NULL,
    last_seen_at  timestamptz NOT NULL,   -- наибольшее received_at среди спанов ресурса, обновляется раз в интервал
    schema_url    text        NULL,
    attributes    jsonb       NOT NULL,
    CONSTRAINT resource_pk PRIMARY KEY (resource_hash)
);
CREATE INDEX resource_last_seen_idx ON tc.resource (last_seen_at);

--changeset tc:001-02-span
-- Первичного ключа нет намеренно. PK секционированной таблицы обязан включать ключ секционирования, то есть
-- мог бы быть только (trace_id, span_id, received_at). Но received_at — техническая метка приёма из Kafka,
-- а не часть идентичности спана: логическая идентичность (trace_id, span_id) ограничением не выразить, потому
-- что уникальность без ключа секционирования на секционированной таблице не enforce'ится. Поэтому вместо PK —
-- UNIQUE по тем же колонкам: он дедуплицирует повторные вставки рекорда (ON CONFLICT DO NOTHING писателя)
-- и обслуживает поиск трейса по идентификатору, не претендуя на роль идентичности сущности.
CREATE TABLE tc.span (
    received_at      timestamptz NOT NULL,   -- метка записи Kafka; ключ секционирования
    start_time       timestamptz NOT NULL,   -- начало спана, микросекунды (наносекунды усечены до записи)
    span_id          bigint      NOT NULL,
    duration_ns      bigint      NOT NULL,   -- точная длительность: конец минус начало в наносекундах
    parent_span_id   bigint      NULL,       -- NULL у корневого спана
    resource_hash    bigint      NOT NULL,   -- resource.resource_hash (без внешнего ключа: партиции недолговечны)
    trace_id         uuid        NOT NULL,
    flags            int         NOT NULL,   -- флаги спана OTLP: младший байт — флаги W3C, старше — биты родителя
    kind             smallint    NOT NULL,   -- OTLP SpanKind: 0 UNSPECIFIED … 5 CONSUMER
    status_code      smallint    NOT NULL,   -- 0 UNSET, 1 OK, 2 ERROR
    service_name     text        NOT NULL,   -- атрибут ресурса service.name, скопирован для сводок
    name             text        NOT NULL,
    scope_name       text        NOT NULL,
    scope_version    text        NULL,
    status_message   text        STORAGE MAIN COMPRESSION lz4 NULL,
    trace_state      text        NULL,
    dropped_counts   jsonb       NULL,       -- только если продюсер отбросил атрибуты, события или ссылки
    scope_attributes jsonb       NULL,
    attributes       jsonb       STORAGE MAIN COMPRESSION lz4 NOT NULL DEFAULT '{}'::jsonb,
    events           jsonb       STORAGE MAIN COMPRESSION lz4 NULL,
    links            jsonb       STORAGE MAIN COMPRESSION lz4 NULL,
    -- обслуживает поиск трейса по идентификатору и делает повторную запись невидимой
    CONSTRAINT span_uk          UNIQUE (trace_id, span_id, received_at),
    CONSTRAINT span_span_id_ck  CHECK (span_id <> 0),
    CONSTRAINT span_duration_ck CHECK (duration_ns >= 0),
    CONSTRAINT span_kind_ck     CHECK (kind BETWEEN 0 AND 5),
    CONSTRAINT span_status_ck   CHECK (status_code BETWEEN 0 AND 2)
) PARTITION BY RANGE (received_at);
CREATE INDEX span_span_id_idx ON tc.span (span_id);

--changeset tc:001-03-trace-attribute
-- Поисковый индекс: одна строка на каждое поисковое значение атрибута каждого спана.
-- Первичного ключа нет по той же причине, что и у span: PK обязан включать received_at, а такой кортеж не
-- является идентичностью строки — строка атрибута идентифицируется спаном и ключом, но enforce'ить это без
-- ключа секционирования нельзя. UNIQUE ниже — технический: дедупликация повторных вставок (включая дубли
-- внутри одного INSERT, что проверено на спайке) и покрывающий индекс поиска, а не ключ сущности.
CREATE TABLE tc.trace_attribute (
    received_at timestamptz NOT NULL,   -- то же, что у спана; ключ секционирования
    start_time  timestamptz NOT NULL,   -- начало спана, для упорядочения и фильтров по времени
    span_id     bigint      NOT NULL,
    trace_id    uuid        NOT NULL,
    key         text        COLLATE "C" NOT NULL,
    value       text        COLLATE "C" NOT NULL,   -- каноническая текстовая форма; длина ограничена настройкой
    CONSTRAINT trace_attribute_uk UNIQUE (key, value, trace_id, span_id, received_at) INCLUDE (start_time)
) PARTITION BY RANGE (received_at);
CREATE INDEX trace_attribute_trace_idx ON tc.trace_attribute (trace_id, key) INCLUDE (value, span_id, start_time);

--changeset tc:001-04-data-partition
-- Учёт партиций, созданных tc.ensure_partitions, чтобы их границы были известны без разбора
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
