--liquibase formatted sql

-- Права схемы tc. Применяется заново при любом изменении этого файла, поэтому исправление права — это правка здесь.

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
