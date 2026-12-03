--liquibase formatted sql

-- Обслуживание партиций. Функции работают с правами владельца (SECURITY DEFINER), поэтому роль ingester'а может
-- создавать и удалять партиции, не владея таблицами. search_path зафиксирован против подмены объектов.
-- Все интервальные аргументы — фиксированное число секунд (Java-адаптеры передают make_interval(secs => …)):
-- календарные интервалы (месяцы или дни через переход на летнее время в сессии не в UTC) рассогласовали бы сетку.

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
        -- забыть партиции, чьи таблицы уже не существуют (удалены вручную), чтобы диапазон создался заново
        DELETE FROM tc.data_partition d
        WHERE d.parent_table = v_parent AND to_regclass(format('tc.%I', d.partition_name)) IS NULL;
        v_lower := date_bin(p_width, p_from, timestamptz '2000-01-01 00:00:00+00');
        WHILE v_lower < p_until LOOP
            -- диапазон, уже покрытый (возможно, партицией старой ширины), пропускается
            SELECT upper_bound INTO v_covered_until FROM tc.data_partition
            WHERE parent_table = v_parent AND lower_bound <= v_lower AND upper_bound > v_lower;
            IF FOUND THEN
                v_lower := v_covered_until;
                CONTINUE;
            END IF;
            -- никогда не пересекаться со следующей существующей партицией
            SELECT min(lower_bound) INTO v_next_lower FROM tc.data_partition
            WHERE parent_table = v_parent AND lower_bound > v_lower;
            v_upper := least(v_lower + p_width, coalesce(v_next_lower, 'infinity'));
            -- микросекунды в имени: субсекундные сетки ширин иначе давали бы одинаковые имена
            v_name  := format('%s_p%s', v_parent, to_char(v_lower AT TIME ZONE 'UTC', 'YYYYMMDD"t"HH24MISSUS'));
            -- CREATE … PARTITION OF берёт ACCESS EXCLUSIVE на родителя и ждал бы за каждым читателем и открытой
            -- вставкой; CREATE + ATTACH берёт лишь SHARE UPDATE EXCLUSIVE, не конфликтуя ни с тем, ни с другим.
            -- Партиции только дописываются и недолговечны, поэтому autovacuum для них выключен.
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
-- Статистика планировщика для родителей и каждой партиции. Не-владелец не может их ANALYZE'ить: PostgreSQL лишь
-- предупреждает и пропускает таблицу, а MAINTAIN на родителе не распространяется на партиции.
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
