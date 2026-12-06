--liquibase formatted sql

--changeset tc:004-01-operation-work-request
-- Persistent pending state вместо high-water по received_at: commit order не влияет на выборку. Каждый span upsert
-- увеличивает request_version, не трогая processed_version. Projector фиксирует обработанную версию только CAS после
-- обработки trace всеми definitions; concurrent upsert меняет request_version и тем самым оставляет работу pending.
CREATE TABLE tc.operation_work_request (
    trace_id          uuid        PRIMARY KEY,
    request_version   bigint      NOT NULL,
    processed_version bigint      NULL,
    last_requested_at timestamptz NOT NULL,
    CONSTRAINT operation_work_request_version_ck CHECK (request_version > 0),
    CONSTRAINT operation_work_request_processed_ck CHECK (
        processed_version IS NULL OR
        (processed_version > 0 AND processed_version <= request_version))
);
COMMENT ON TABLE tc.operation_work_request IS 'Pending trace для всех definitions; processed_version меняется только CAS на захваченную request_version, поэтому поздние commits и новые спаны не теряются.';
COMMENT ON COLUMN tc.operation_work_request.processed_version IS 'NULL или версия, меньшая request_version, означает pending; никакого исключения по received_at или checkpoint high-water нет.';
-- Завершённые записи можно удалять после обычного retention; новый поздний спан создаст строку заново.
CREATE INDEX operation_work_request_cleanup_idx ON tc.operation_work_request (last_requested_at);
