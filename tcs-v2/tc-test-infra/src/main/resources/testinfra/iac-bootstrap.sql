-- То, что инфраструктура как код делает до запуска tc-schema-migrator: роли и пустая схема tc.
-- Выполняется один раз на JVM суперпользователем контейнера. Идемпотентно, поэтому переиспользуемый контейнер
-- (локально testcontainers.reuse.enable=true) может применить скрипт снова. Пароли только тестовые: имя роли = пароль.
DO $$
DECLARE
    r record;
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'tc_owner') THEN
        CREATE ROLE tc_owner NOLOGIN;
    END IF;
    FOR r IN SELECT * FROM (VALUES ('tc_migrator', true),
                                   ('tc_ingester', false),
                                   ('tc_query', false)) AS v(name, owner_member)
    LOOP
        IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = r.name) THEN
            EXECUTE format('CREATE ROLE %I LOGIN PASSWORD %L', r.name, r.name);
            IF r.owner_member THEN
                EXECUTE format('GRANT tc_owner TO %I', r.name);
            END IF;
        END IF;
    END LOOP;
END
$$;

CREATE SCHEMA IF NOT EXISTS tc AUTHORIZATION tc_owner;
