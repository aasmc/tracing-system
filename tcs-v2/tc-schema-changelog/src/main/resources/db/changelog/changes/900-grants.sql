--liquibase formatted sql

-- Права схемы tc. Применяется заново при любом изменении этого файла, поэтому исправление права — это правка здесь.

--changeset tc:900-01-grants runOnChange:true
REVOKE ALL ON SCHEMA tc FROM PUBLIC;
REVOKE EXECUTE ON ALL FUNCTIONS IN SCHEMA tc FROM PUBLIC;
ALTER DEFAULT PRIVILEGES FOR ROLE tc_owner REVOKE EXECUTE ON FUNCTIONS FROM PUBLIC;
GRANT USAGE ON SCHEMA tc TO tc_ingester, tc_query;

-- tc_ingester
GRANT SELECT, INSERT, UPDATE (last_seen_at) ON tc.resource TO tc_ingester;
-- Обычные строки читаются только для backfill новых правил; изменять и удалять их ingester по-прежнему не может.
GRANT SELECT, INSERT ON tc.span, tc.trace_attribute TO tc_ingester;
GRANT SELECT ON tc.data_partition, tc.runtime_settings_revision TO tc_ingester;
GRANT SELECT ON tc.important_rule, tc.important_rule_criterion TO tc_ingester;
GRANT SELECT, INSERT, UPDATE, DELETE ON tc.important_trace,
                                        tc.important_trace_rule_match,
                                        tc.important_span,
                                        tc.important_trace_attribute,
                                        tc.important_resource TO tc_ingester;
-- Upsert читает только служебные версии при увеличении request_version; содержимое спанов здесь недоступно.
GRANT SELECT, INSERT, UPDATE ON tc.operation_work_request TO tc_ingester;
GRANT EXECUTE ON FUNCTION tc.ensure_partitions(timestamptz, timestamptz, interval),
                          tc.drop_partitions_ending_before(timestamptz, interval),
                          tc.delete_resources_last_seen_before(timestamptz),
                          tc.analyze_data_tables() TO tc_ingester;

-- tc_query
GRANT SELECT ON tc.resource, tc.span, tc.trace_attribute, tc.data_partition TO tc_query;
-- Настройки глобальные: query выполняет CRUD от имени admin и атомарно увеличивает ревизию.
GRANT SELECT, UPDATE ON tc.runtime_settings_revision TO tc_query;
GRANT SELECT, INSERT, UPDATE, DELETE ON tc.analytics_widget,
                                        tc.analytics_widget_criterion,
                                        tc.important_rule,
                                        tc.important_rule_criterion TO tc_query;
-- Долговременные данные доступны читателю только для запросов; сроки и содержимое меняет ingester.
GRANT SELECT ON tc.important_trace,
                tc.important_trace_rule_match,
                tc.important_span,
                tc.important_trace_attribute,
                tc.important_resource TO tc_query;
-- Проекция операций строится query в фоне, поэтому эти четыре таблицы — его единственные изменяемые данные.
GRANT SELECT, INSERT, UPDATE, DELETE ON tc.operation_instance,
                                        tc.operation_trace,
                                        tc.operation_correlation,
                                        tc.operation_projection_checkpoint TO tc_query;
-- Query читает pending, публикует живые строки при первичном построении и удаляет завершённые при cleanup.
GRANT SELECT, INSERT, UPDATE, DELETE ON tc.operation_work_request TO tc_query;
