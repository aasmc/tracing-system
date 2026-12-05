--liquibase formatted sql

-- Настройки, долговременные копии важных трейсов и проекция бизнес-операций не секционируются.
-- Их срок жизни не совпадает с часовыми партициями обычных данных, поэтому логическая идентичность выражена настоящими PK.

--changeset tc:003-01-runtime-settings-revision
-- Единственная строка — общий маркер изменения настроек. Ревизия увеличивается в транзакции изменения настроек,
-- чтобы ingester перечитывал согласованный снимок правил, а не отдельные строки.
CREATE TABLE tc.runtime_settings_revision (
    singleton boolean PRIMARY KEY DEFAULT true,
    revision  bigint  NOT NULL,
    CONSTRAINT runtime_settings_revision_singleton_ck CHECK (singleton),
    CONSTRAINT runtime_settings_revision_value_ck CHECK (revision >= 0)
);
COMMENT ON TABLE tc.runtime_settings_revision IS 'Единственная ревизия всех глобальных настроек; ноль означает исходное состояние без изменений.';
INSERT INTO tc.runtime_settings_revision (singleton, revision) VALUES (true, 0);

--changeset tc:003-02-analytics-widget
CREATE TABLE tc.analytics_widget (
    id              uuid        PRIMARY KEY,
    name            text        NOT NULL,
    metric_type     text        NOT NULL,
    definition_name text        NULL,
    group_by_key    text        NULL,
    position        int         NOT NULL,
    enabled         boolean     NOT NULL,
    version         bigint      NOT NULL,
    created_at      timestamptz NOT NULL,
    updated_at      timestamptz NOT NULL,
    CONSTRAINT analytics_widget_name_ck CHECK (btrim(name) <> ''),
    CONSTRAINT analytics_widget_metric_ck CHECK (metric_type IN ('TRACES', 'OPERATIONS')),
    CONSTRAINT analytics_widget_definition_ck CHECK (
        (metric_type = 'TRACES' AND definition_name IS NULL)
        OR (metric_type = 'OPERATIONS' AND (definition_name IS NULL OR btrim(definition_name) <> ''))
    ),
    CONSTRAINT analytics_widget_group_ck CHECK (group_by_key IS NULL OR btrim(group_by_key) <> ''),
    CONSTRAINT analytics_widget_position_ck CHECK (position >= 0),
    CONSTRAINT analytics_widget_version_ck CHECK (version > 0),
    CONSTRAINT analytics_widget_time_ck CHECK (updated_at >= created_at)
);
COMMENT ON TABLE tc.analytics_widget IS 'Глобальная настройка виджета; definition_name NULL означает все операции, для трейсов колонка всегда NULL; group_by_key NULL даёт скалярный результат.';
CREATE INDEX analytics_widget_order_idx ON tc.analytics_widget (position, id);

--changeset tc:003-03-analytics-widget-criterion
-- position задаёт устойчивый порядок и одновременно ограничивает настройку двадцатью критериями.
CREATE TABLE tc.analytics_widget_criterion (
    widget_id uuid NOT NULL,
    position  int  NOT NULL,
    key       text COLLATE "C" NOT NULL,
    value     text COLLATE "C" NOT NULL,
    CONSTRAINT analytics_widget_criterion_pk PRIMARY KEY (widget_id, position),
    CONSTRAINT analytics_widget_criterion_fk FOREIGN KEY (widget_id)
        REFERENCES tc.analytics_widget (id) ON DELETE CASCADE,
    CONSTRAINT analytics_widget_criterion_position_ck CHECK (position BETWEEN 0 AND 19),
    CONSTRAINT analytics_widget_criterion_key_ck CHECK (btrim(key) <> ''),
    CONSTRAINT analytics_widget_criterion_value_ck CHECK (btrim(value) <> ''),
    CONSTRAINT analytics_widget_criterion_pair_uk UNIQUE (widget_id, key, value)
);
COMMENT ON TABLE tc.analytics_widget_criterion IS 'Упорядоченные точные критерии виджета, объединяемые через AND; позиции нумеруются от нуля до девятнадцати.';

--changeset tc:003-04-important-rule
CREATE TABLE tc.important_rule (
    id                uuid        PRIMARY KEY,
    name              text        NOT NULL,
    retention_seconds bigint      NOT NULL,
    enabled           boolean     NOT NULL,
    version           bigint      NOT NULL,
    created_at        timestamptz NOT NULL,
    updated_at        timestamptz NOT NULL,
    CONSTRAINT important_rule_name_ck CHECK (btrim(name) <> ''),
    CONSTRAINT important_rule_retention_ck CHECK (retention_seconds BETWEEN 1 AND 31536000),
    CONSTRAINT important_rule_version_ck CHECK (version > 0),
    CONSTRAINT important_rule_time_ck CHECK (updated_at >= created_at)
);
COMMENT ON TABLE tc.important_rule IS 'Правило важности; retention_seconds хранится целыми секундами от одной секунды до 365 суток.';
COMMENT ON COLUMN tc.important_rule.retention_seconds IS 'Срок новых совпадений от первого received_at трейса; изменение не пересчитывает старые сроки.';

--changeset tc:003-05-important-rule-criterion
CREATE TABLE tc.important_rule_criterion (
    rule_id  uuid NOT NULL,
    position int  NOT NULL,
    key      text COLLATE "C" NOT NULL,
    value    text COLLATE "C" NOT NULL,
    CONSTRAINT important_rule_criterion_pk PRIMARY KEY (rule_id, position),
    CONSTRAINT important_rule_criterion_fk FOREIGN KEY (rule_id)
        REFERENCES tc.important_rule (id) ON DELETE CASCADE,
    CONSTRAINT important_rule_criterion_position_ck CHECK (position BETWEEN 0 AND 19),
    CONSTRAINT important_rule_criterion_key_ck CHECK (btrim(key) <> ''),
    CONSTRAINT important_rule_criterion_value_ck CHECK (btrim(value) <> ''),
    CONSTRAINT important_rule_criterion_pair_uk UNIQUE (rule_id, key, value)
);
COMMENT ON TABLE tc.important_rule_criterion IS 'От одного до двадцати упорядоченных критериев правила, объединяемых через AND; содержательность непустого списка проверяет приложение.';

--changeset tc:003-06-important-trace
CREATE TABLE tc.important_trace (
    trace_id          uuid        PRIMARY KEY,
    first_received_at timestamptz NOT NULL,
    last_received_at  timestamptz NOT NULL,
    expires_at        timestamptz NOT NULL,
    has_errors        boolean     NOT NULL,
    created_at        timestamptz NOT NULL,
    updated_at        timestamptz NOT NULL,
    CONSTRAINT important_trace_received_ck CHECK (last_received_at >= first_received_at),
    CONSTRAINT important_trace_expiry_ck CHECK (expires_at > first_received_at),
    CONSTRAINT important_trace_time_ck CHECK (updated_at >= created_at)
);
COMMENT ON TABLE tc.important_trace IS 'Корень долговременного хранения трейса; удаление истёкшей строки каскадно удаляет все его части.';
COMMENT ON COLUMN tc.important_trace.expires_at IS 'Наибольший срок среди совпавших правил, отсчитанный от first_received_at; поздние спаны его не продлевают.';
CREATE INDEX important_trace_expiry_idx ON tc.important_trace (expires_at, trace_id);
CREATE INDEX important_trace_received_idx ON tc.important_trace (first_received_at, trace_id);

--changeset tc:003-07-important-trace-rule-match
-- rule_id и rule_name — исторический снимок. FK на important_rule намеренно отсутствует: удаление настройки
-- не должно ни удалять важный трейс, ни блокироваться его совпадениями.
CREATE TABLE tc.important_trace_rule_match (
    trace_id  uuid        NOT NULL,
    rule_id   uuid        NOT NULL,
    rule_name text        NOT NULL,
    matched_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    CONSTRAINT important_trace_rule_match_pk PRIMARY KEY (trace_id, rule_id),
    CONSTRAINT important_trace_rule_match_trace_fk FOREIGN KEY (trace_id)
        REFERENCES tc.important_trace (trace_id) ON DELETE CASCADE,
    CONSTRAINT important_trace_rule_match_name_ck CHECK (btrim(rule_name) <> '')
);
COMMENT ON TABLE tc.important_trace_rule_match IS 'Снимок совпавшего правила; rule_id и rule_name сохраняются после удаления настройки, expires_at не продлевается.';
CREATE INDEX important_trace_rule_match_rule_idx ON tc.important_trace_rule_match (rule_id, trace_id);

--changeset tc:003-08-important-span
-- Полный набор колонок обычного span. Несекционированная копия имеет логический PK (trace_id, span_id)
-- и каскад от реестра, поэтому после истечения срока не остаётся отдельных спанов.
CREATE TABLE tc.important_span (
    received_at      timestamptz NOT NULL,
    start_time       timestamptz NOT NULL,
    span_id          bigint      NOT NULL,
    duration_ns      bigint      NOT NULL,
    parent_span_id   bigint      NULL,
    resource_hash    bigint      NOT NULL,
    trace_id         uuid        NOT NULL,
    flags            int         NOT NULL,
    kind             smallint    NOT NULL,
    status_code      smallint    NOT NULL,
    service_name     text        NOT NULL,
    name             text        NOT NULL,
    scope_name       text        NOT NULL,
    scope_version    text        NULL,
    status_message   text        STORAGE MAIN COMPRESSION lz4 NULL,
    trace_state      text        NULL,
    dropped_counts   jsonb       NULL,
    scope_attributes jsonb       NULL,
    attributes       jsonb       STORAGE MAIN COMPRESSION lz4 NOT NULL DEFAULT '{}'::jsonb,
    events           jsonb       STORAGE MAIN COMPRESSION lz4 NULL,
    links            jsonb       STORAGE MAIN COMPRESSION lz4 NULL,
    CONSTRAINT important_span_pk PRIMARY KEY (trace_id, span_id),
    CONSTRAINT important_span_trace_fk FOREIGN KEY (trace_id)
        REFERENCES tc.important_trace (trace_id) ON DELETE CASCADE,
    CONSTRAINT important_span_span_id_ck CHECK (span_id <> 0),
    CONSTRAINT important_span_duration_ck CHECK (duration_ns >= 0),
    CONSTRAINT important_span_kind_ck CHECK (kind BETWEEN 0 AND 5),
    CONSTRAINT important_span_status_ck CHECK (status_code BETWEEN 0 AND 2)
);
COMMENT ON TABLE tc.important_span IS 'Полная долговременная копия спана; received_at сохраняет исходную метку Kafka, но не является ключом секционирования.';
COMMENT ON COLUMN tc.important_span.resource_hash IS 'Ссылка на копию ресурса без FK: ресурсы разделяются трейсами и удаляются отдельной очисткой осиротевших строк.';
CREATE INDEX important_span_span_id_idx ON tc.important_span (span_id);
CREATE INDEX important_span_start_time_idx ON tc.important_span (start_time);
CREATE INDEX important_span_trace_start_idx ON tc.important_span (trace_id, start_time);

--changeset tc:003-09-important-trace-attribute
CREATE TABLE tc.important_trace_attribute (
    received_at timestamptz NOT NULL,
    start_time  timestamptz NOT NULL,
    span_id     bigint      NOT NULL,
    trace_id    uuid        NOT NULL,
    key         text        COLLATE "C" NOT NULL,
    value       text        COLLATE "C" NOT NULL,
    CONSTRAINT important_trace_attribute_pk PRIMARY KEY (key, value, trace_id, span_id, received_at),
    CONSTRAINT important_trace_attribute_span_fk FOREIGN KEY (trace_id, span_id)
        REFERENCES tc.important_span (trace_id, span_id) ON DELETE CASCADE
);
COMMENT ON TABLE tc.important_trace_attribute IS 'Долговременная копия поискового значения атрибута; естественный PK дедуплицирует повторную запись Kafka.';
CREATE INDEX important_trace_attribute_lookup_idx ON tc.important_trace_attribute (key, value, start_time);
CREATE INDEX important_trace_attribute_trace_idx ON tc.important_trace_attribute (trace_id, key)
    INCLUDE (value, span_id, start_time);

--changeset tc:003-10-important-resource
CREATE TABLE tc.important_resource (
    resource_hash bigint      PRIMARY KEY,
    schema_url    text        NULL,
    attributes    jsonb       NOT NULL,
    last_seen_at  timestamptz NOT NULL
);
COMMENT ON TABLE tc.important_resource IS 'Разделяемая копия OTLP-ресурса важных спанов; строка удаляется отдельно, когда на неё не остаётся ссылок.';
COMMENT ON COLUMN tc.important_resource.schema_url IS 'NULL означает отсутствие schema URL в исходном OTLP-ресурсе.';

--changeset tc:003-11-operation-instance
CREATE TABLE tc.operation_instance (
    id              uuid        PRIMARY KEY,
    definition_name text        NOT NULL,
    primary_values  jsonb       NOT NULL DEFAULT '[]'::jsonb,
    started_at      timestamptz NOT NULL,
    ended_at        timestamptz NOT NULL,
    has_errors      boolean     NOT NULL,
    truncated       boolean     NOT NULL,
    updated_at      timestamptz NOT NULL,
    CONSTRAINT operation_instance_definition_ck CHECK (btrim(definition_name) <> ''),
    CONSTRAINT operation_instance_time_ck CHECK (ended_at >= started_at)
);
COMMENT ON TABLE tc.operation_instance IS 'Материализованная бизнес-операция; primary_values — JSON-массив различных значений первичного ключа.';
CREATE INDEX operation_instance_definition_time_idx ON tc.operation_instance (definition_name, started_at, id);
CREATE INDEX operation_instance_time_idx ON tc.operation_instance (started_at, id);

--changeset tc:003-12-operation-trace
-- FK на обычные и важные трейсы нет намеренно: membership — метаданные операции. После часового expiry
-- неважного трейса операция остаётся частичной, а после истечения важного member сроки чистит projector.
CREATE TABLE tc.operation_trace (
    operation_id     uuid        NOT NULL,
    trace_id         uuid        NOT NULL,
    trace_started_at timestamptz NOT NULL,
    has_errors       boolean     NOT NULL,
    is_important     boolean     NOT NULL,
    CONSTRAINT operation_trace_pk PRIMARY KEY (operation_id, trace_id),
    CONSTRAINT operation_trace_operation_fk FOREIGN KEY (operation_id)
        REFERENCES tc.operation_instance (id) ON DELETE CASCADE
);
COMMENT ON TABLE tc.operation_trace IS 'Связь операции с трейсом без FK на хранилище трейсов; is_important определяет более долгий retention метаданных.';
CREATE INDEX operation_trace_trace_idx ON tc.operation_trace (trace_id, operation_id);

--changeset tc:003-13-operation-correlation
CREATE TABLE tc.operation_correlation (
    operation_id     uuid NOT NULL,
    definition_name  text NOT NULL,
    key              text COLLATE "C" NOT NULL,
    value            text COLLATE "C" NOT NULL,
    CONSTRAINT operation_correlation_pk PRIMARY KEY (operation_id, key, value),
    CONSTRAINT operation_correlation_operation_fk FOREIGN KEY (operation_id)
        REFERENCES tc.operation_instance (id) ON DELETE CASCADE,
    CONSTRAINT operation_correlation_definition_ck CHECK (btrim(definition_name) <> ''),
    CONSTRAINT operation_correlation_key_ck CHECK (btrim(key) <> ''),
    CONSTRAINT operation_correlation_value_ck CHECK (btrim(value) <> '')
);
COMMENT ON TABLE tc.operation_correlation IS 'Значение корреляции операции; definition_name денормализован для прямого поиска связывания без join.';
CREATE INDEX operation_correlation_lookup_idx ON tc.operation_correlation (definition_name, key, value);

--changeset tc:003-14-operation-projection-checkpoint
CREATE TABLE tc.operation_projection_checkpoint (
    definition_name        text        PRIMARY KEY,
    definition_fingerprint text        NOT NULL,
    last_received_at       timestamptz NULL,
    last_trace_id          uuid        NULL,
    projected_at           timestamptz NOT NULL,
    CONSTRAINT operation_projection_checkpoint_definition_ck CHECK (btrim(definition_name) <> ''),
    CONSTRAINT operation_projection_checkpoint_fingerprint_ck CHECK (btrim(definition_fingerprint) <> ''),
    CONSTRAINT operation_projection_checkpoint_position_ck CHECK (
        (last_received_at IS NULL AND last_trace_id IS NULL)
        OR (last_received_at IS NOT NULL AND last_trace_id IS NOT NULL)
    )
);
COMMENT ON TABLE tc.operation_projection_checkpoint IS 'Позиция проекции одного определения; обе колонки последней позиции NULL, пока не обработан ни один трейс.';
COMMENT ON COLUMN tc.operation_projection_checkpoint.definition_fingerprint IS 'Снимок определения для обнаружения изменения ключей корреляции и полной перестройки проекции.';
