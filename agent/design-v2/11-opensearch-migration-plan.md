# 11 — Пошаговый план первоначального внедрения OpenSearch в TCS v2

**Дата:** 2026-12-07  
**Статус:** MVP для функционального демо; Phase 6 принята, выполняется Phase 7 — первое развёртывание и функциональная приёмка. Нагрузочные и production-HA проверки отложены по указанию пользователя.
**Целевая версия:** OpenSearch 3.10.1, `opensearch-java` 3.11.0. При выборе зависимостей всегда проверяется последняя стабильная версия на текущий момент; после проверки совместимости её точный номер фиксируется в Maven/Docker. Плавающий `latest` в эксплуатационных манифестах запрещён.  
**Топология MVP:** один экземпляр OpenSearch, `number_of_shards=1`, `number_of_replicas=0`, `wait_for_active_shards=1`. Главный критерий — корректная логика приложения и функциональное демо, а не ёмкость или отказоустойчивость кластера.

Связанные документы: [02 — высокоуровневый проект](02-high-level-design.md) · [04 — текущее хранилище](04-storage-design.md) · [09 — базовый план](09-implementation-plan.md) · [10 — аналитика и важные трейсы](10-analytics-and-important-traces-plan.md).

---

## 1. Итоговое решение

Реализовать TCS v2 **сразу поверх OpenSearch с пустого хранилища**, как при первоначальном внедрении. Обычные и важные спаны, поисковые атрибуты, ресурсы, настройки, проекции бизнес-операций, очередь проектора и служебные checkpoint’ы хранятся только в OpenSearch. PostgreSQL не является ни источником данных, ни резервным хранилищем, ни временным участником новой архитектуры.

**Перенос существующих данных не требуется и в план не входит.** Не нужны backfill из PostgreSQL, reconciliation двух хранилищ, двойная запись, второй consumer group для shadow-миграции, backend-переключатели, reverse export или откат на PostgreSQL. Существующие таблицы и локальные PostgreSQL-volumes не читаются новой реализацией и не удаляются этим планом.

Рекомендуемый путь:

1. Доказать совместимость Java 25, клиента и сервера, точность запросов и профиль нагрузки M.
2. Реализовать OpenSearch-адаптеры за существующими портами `tc-persistence`, не меняя REST API и домен.
3. Проверить идемпотентность обычного Kafka consumer’а на детерминированных документных ID; offsets фиксируются только после полной подтверждённой записи.
4. Запустить полный стек с пустых индексов и пройти контрактные, integration, UI и live demo-проверки.
5. После успешной приёмки удалить JDBC/Liquibase/PostgreSQL из кода, тестовой инфраструктуры и новых развёртываний.
6. Настроить эксплуатационные snapshot’ы OpenSearch и проверить восстановление на отдельный кластер.

Главные технические ограничения — отсутствие у OpenSearch многоуровневых ACID-транзакций, независимая обработка элементов Bulk API и near-real-time видимость поиска ([D1], [D2], [D4]). Они решаются идемпотентной записью и повтором пакета, а не переносом данных или распределённой транзакцией двух баз.

---

## 2. Область, допущения и критерии успеха

### 2.1 Сохраняемые контракты

- Формат Kafka, OTLP-декодирование, DLQ, searchable-заголовки и стартер не меняются; текущий путь записи описан в [C1], [C2].
- URL, JSON, HTTP-статусы, cursor, optimistic version настроек и OpenAPI остаются совместимыми; перечень эндпоинтов фиксируется по [C3].
- Повтор Kafka не создаёт новых логических строк; смещения фиксируются только после подтверждённой записи ([C1], [C4]).
- Обычный retention остаётся привязанным к `received_at`, сетка по умолчанию — 10 минут, фактическое окно — 60–70 минут ([C5]).
- AND критериев действует **по трейсу**, а не по одному спану; порядок поиска — `trace_id DESC`, cursor не зависит от поздно меняющегося агрегата ([C6]).
- Важный трейс сохраняет исходные `firstReceivedAt`, `expiresAt` и снимки совпавших правил; поздний спан не продлевает срок ([C7]).
- Повторное связывание операций не дублирует members/correlations; merge выбирает наименьший UUID, а work request не теряет конкурентное обновление ([C8], [C9]).
- Аналитические счётчики точные. `cardinality` запрещён, поскольку официальная документация прямо называет его приближённым ([D15]).

### 2.2 Сознательно допустимые отличия от PostgreSQL-реализации

- Поиск OpenSearch виден после refresh, а не сразу после подтверждения записи. Целевой NFR — по-прежнему p95 Kafka → searchable ≤ 10 с. Не применять `refresh=true` к каждому пакету; использовать обычный refresh, а `wait_for` — только там, где последующий шаг действительно читает записанное ([D2], [D17]).
- Один HTTP-запрос получает согласованный набор поисковых чтений через Point in Time. Межстраничный cursor остаётся «живым», как и сейчас; PIT ID не добавляется в публичный API ([D11], [D12], [C10]).
- Во время merge операции кратковременно существуют winner и tombstone loser. Чтение обязано разрешать `mergedInto`; это заменяет атомарный SQL merge и не меняет внешний результат ([C8], [D1]).
- Время старта спана остаётся усечённым до микросекунд для совместимости порядка. `date_nanos` используется для `start_time` и вычисленного `end_time`, чтобы не потерять наносекунды длительности при агрегации конца трейса ([D18], [C5]).

### 2.3 Допущения плана

- **MVP-ограничение пользователя (2026-12-07):** реализуем только функциональное демо в одном экземпляре OpenSearch. Каждый индекс имеет один primary shard и ноль реплик; шардирование, отказоустойчивость, потеря узла, кластерная топология и нагрузочные профили не проверяются и не являются gate переходов. Все противоречащие этому production-параметры ниже отложены до отдельного указания.
- Подход к тестам — **TDD/contract first**: сначала воспроизводящее поведение испытание, затем адаптер; каждая задача завершается успешными unit/integration/E2E-проверками на небольших функциональных наборах без нагрузки.
- Первый запуск начинается с пустых индексов. Штатная обработка записей, уже находящихся в Kafka, выполняется по обычной политике consumer group и не считается переносом PostgreSQL-данных.
- Исторические PostgreSQL-строки, настройки и важные трейсы не экспортируются. Требуемые для нового демо правила и виджеты создаются заново существующим `demo-settings-init`.
- Существующий `ImportantBackfill` сохраняется: он заново проверяет **живые OpenSearch-спаны** при изменении правил важности и не является переносом данных из PostgreSQL.
- Профиль M обязателен: 20 000 спанов/с в среднем, 60 000 спанов/с на пике; профили L и мультитенантность в этот план не входят ([C11]).
- Продакшен-конфигурация кластера определяется бенчмарком. Начальная расчётная топология для него — три data-узла, одна реплика каждого primary shard, отдельные cluster-manager узлы; это не окончательное обещание ёмкости.
- Откат означает возврат на предыдущую версию приложения/конфигурации до создания новых данных либо восстановление OpenSearch из snapshot; обратный перенос новых данных в PostgreSQL не проектируется.
- Стоимость кластера и production-политика snapshot retention утверждаются после бенчмарка; существующие PostgreSQL-backup этот план не изменяет.

### 2.4 Go/No-Go

Первое OpenSearch-развёртывание считается готовым только при одновременном выполнении:

- Все контрактные, integration и live demo-проверки проходят на пустом хранилище; отличий от зафиксированного API, кроме §2.2, нет.
- Повтор одинаковых Kafka-записей и повтор после частичного Bulk создают те же документы, без дублей и скрытых ошибок.
- Пик 60 000 спанов/с выдерживается 2 часа без потерянных записей, неограниченного роста lag, circuit breaker или скрытых Bulk errors.
- p95 Kafka → searchable ≤ 10 с; p95 trace by id < 500 мс, span by id < 300 мс, attribute search < 1 с, business operation < 1 с на принятом наборе нагрузки ([C11]).
- Все запросы с `size=0` и агрегациями проверяются на отсутствие усечения; частичные ответы не превращаются в успешные HTTP-ответы ([D13]).
- После пика lag возвращается в рабочий диапазон, все shard’ы зелёные, snapshot восстановлен на отдельном кластере и проверен через golden API.
- В новом развёртывании отсутствуют datasource, JDBC/Liquibase-зависимости и обращения к PostgreSQL; запуск не требует старых volumes или данных.

---

## 3. Какое хранилище создаётся заново

Новая схема не ограничивается спанами и поисковыми атрибутами. Её форма определяется текущими доменными портами и контрактами, а не переносом физических строк PostgreSQL. Источник требований — [C5], [C7], [C9] и адаптеры `tc-persistence`.

| Область | Текущие данные PostgreSQL | Цель OpenSearch |
|---|---|---|
| Горячие спаны | `span`, 10-минутные range-партиции по `received_at` | Отдельные детерминированные индексы по временному бакету |
| Поиск | `trace_attribute`, одна строка на `(key,value,trace,span,received_at)` | Отдельный документ на то же значение; `keyword` для точного совпадения |
| Ресурсы | Глобальный `resource` с `resource_hash` | Ресурс на `(bucket,resource_hash)`; такой же срок удаления, как у спанов бакета |
| Важные трейсы | Registry, spans, attributes, rules, resources | Отдельные постоянные индексы; registry управляет видимостью и удалением |
| Настройки | Виджеты/правила + критерии + глобальная ревизия | Один документ на виджет/правило; критерии внутри документа |
| Операции | Instance + members + correlations + checkpoint | Один версионный документ операции и отдельный checkpoint |
| Pending-работа | `operation_work_request`, `request_version`, `processed_version` | Один документ на trace ID, явный `pending`, CAS |
| Координация | Advisory locks | Lease-документы + fencing token + CAS |

Причины разделения span и attribute: текущий поиск объединяет значения разных спанов, а хранение всего трейса одним документом вызывало бы перезапись большого документа 3–4 раза и конкуренцию фрагментов. Ограничения append-only data stream и массивов объектов учтены отдельно ([D4], [D6], [C6]).

---

## 4. Ключевые архитектурные решения и обоснования

### ADR-OS-01 — Официальный Java client, без Spring Data OpenSearch

Использовать `org.opensearch.client:opensearch-java` с `ApacheHttpClient5Transport`: это рекомендуемый транспорт, тогда как RestClient transport объявлен deprecated ([D3]). Тонкий собственный слой нужен для контроля concrete index, routing, Bulk item errors, PIT, CAS и точных потоковых агрегаций.

**Обязательный блокер Phase 0:** матрица клиента официально перечисляет JDK только до 21, а проект работает на Java 25. Клиент 3.11.0 выпущен как multi-release JAR с поддержкой Jackson 3 (baseline JDK 17) и сохранением JDK 8 ([D29]); приложение должно использовать Jackson 3 mapper, а не возвращаться к Jackson 2. До проверки нельзя объявлять совместимость: нужны компиляция с `-Werror`, запуск на Java 25, round-trip всех документов, bulk/search/PIT/CAS и dependency-tree без подмены Jackson приложения ([D3], [D21], [D29]). Если spike неуспешен — остановиться и выбрать поддерживаемый HTTP-вариант, а не скрывать проблему excluded-зависимостями.

### ADR-OS-02 — Не писать обычные записи в data stream

Для обычных данных выбраны конкретные временные индексы `tc-{span,attribute,resource}-v1-yyyyMMddTHHmmssZ`, создаваемые заранее. Data stream пишет в **текущий** backing index, а `_id` уникален лишь внутри конкретного индекса. Повтор старой Kafka-записи после rollover мог бы попасть в другой backing index и создать дубль. Детерминированный бакет по `received_at` сохраняет текущую идемпотентность партиции ([D4], [D1], [C5]).

Шаблоны и alias’ы создаются provisioning-job’ом; автоматическое создание индексов отключается. `POST _aliases` применяется для атомарного добавления/удаления read-alias’ов ([D19], [D20]). ISM не является основным вычислителем 10-минутных границ: граница удаления выводится из имени бакета и `RetentionWindow`, а не из возраста создания индекса. Дополнительная ISM-политика допускается только как страховка после проверки, что она не удалит бакет раньше.

### ADR-OS-03 — Детерминированные ID и `create`, без слепого overwrite

- Ordinary span: `_id = traceId + ":" + spanId + ":" + receivedAtEpochMillis`.
- Ordinary attribute: `_id = SHA-256(traceId|spanId|key|value|receivedAtEpochMillis)`.
- Ordinary resource: `_id = unsignedHex(resourceHash)` внутри того же бакета.
- Important span/resource: `_id = traceId + ":" + spanId/resourceHash`; important attribute — хеш текущего естественного ключа.
- Settings/work/checkpoint/operation: исходные UUID/definition/trace ID.

Эти ID повторяют текущие уникальные ключи, включая `received_at` у ordinary-строк ([C5], [C7]). `create` в Bulk предотвращает молчаливую перезапись. HTTP 409 считается успешным дублем только после real-time GET и сравнения `content_hash`; другой payload с тем же ключом является ошибкой, а не «успешной идемпотентностью» ([D1], [D10]).

### ADR-OS-04 — Bulk без иллюзии транзакции

Bulk уменьшает сетевые расходы, но выполняет действия независимо и возвращает результат каждого элемента ([D2]). Поэтому writer:

1. группирует операции по concrete index и ограничивает запрос числом операций и байтами; стартовый диапазон для бенчмарка — 1 000–5 000 операций или 5–15 МБ;
2. проверяет HTTP-ошибку, `errors`, каждый `items[*].error` и shard-результат;
3. повторяет весь логический пакет после retriable failure — детерминированные ID делают повтор безопасным;
4. не фиксирует Kafka offsets при mapping error, непроверенном 409, таймауте или частичном неуспехе;
5. использует в MVP `wait_for_active_shards=1` и `index.translog.durability=request`; последняя настройка fsync’ит primary до acknowledge. Реплики и ожидание нескольких shard’ов относятся к отложенной production-топологии ([D2], [D17]);
6. не использует `refresh=true` на высоконагруженном пути.

Отсутствие атомарности компенсируется повтором, независимыми документами и правилом «ordinary spans/attributes/resources → important copies → work request → offsets». Частичный результат следующей попытки восстанавливается.

### ADR-OS-05 — Потоковое пересечение курсоров вместо неподдерживаемой агрегации

Нельзя строить план на `composite + bucket_selector`: исходный `CompositeAggregationBuilder` возвращает `BucketCardinality.NONE`, потому что buckets composite не могут использоваться так, как требуют pipeline-агрегации ([D22]).

Для каждого уникального `(key,value)` создаётся `composite`-курсор по `trace_id DESC`; `after` всегда берётся из `after_key`, как требует документация ([D5]). Адаптер выполняет k-way merge:

1. На каждом курсоре читается страница trace ID, все курсоры работают в одном PIT.
2. Берётся максимальный текущий ID (порядок descending); остальные потоки продвигаются, пока их ID больше кандидата.
3. Если все головы равны, ID выдаётся; иначе кандидат отбрасывается потоками, у которых он отсутствует.
4. Страницы дочитываются по мере необходимости, до `limit + 1` результатов или исчерпания потока.
5. Для следующей API-страницы все курсоры инициализируются `after = cursorTraceId`.

Память ограничена `criteriaCount × aggregationPageSize`, а не количеством совпадений. Повторяющиеся критерии удаляются до запросов. Это точный аналог `GROUP BY … HAVING count(DISTINCT pair)=N` из [C6].

### ADR-OS-06 — PIT внутри запроса и запрет частичных ответов

`QueryTransactions` сейчас обеспечивает единый PostgreSQL `REPEATABLE READ` snapshot ([C10]). Замена — `OpenSearchReadSession`:

- создаёт PIT на все нужные alias’ы с `allow_partial_pit_creation=false` и минимальным `keep_alive`;
- использует его для всех search/composite/search_after одного бизнес-запроса и обязательно удаляет в `finally`;
- не использует PIT для real-time GET, настроек, lease и CAS;
- задаёт `allow_partial_search_results=false`, `ignore_unavailable=false`, серверный timeout;
- отклоняет `timed_out`, `terminated_early`, ненулевой `_shards.failed` и неполный набор successful/skipped shard’ов;
- преобразует timeout в существующий `QueryTimeoutException`, не возвращая частичную аналитику ([D11], [D12], [D13]).

PIT не передаётся между пользовательскими страницами: текущий API использует живой keyset, и увеличение времени удержания серверных контекстов не требуется.

### ADR-OS-07 — Точные представления идентификаторов и JSON

- `trace_id` — 32 lowercase hex-символа, `span_id` и `parent_span_id` — 16 lowercase hex-символов, `resource_hash` — 16 hex-символов беззнакового представления; тип `keyword`. Фиксированная длина сохраняет текущий беззнаковый порядок UUID/bigint и не сталкивается со знаковым диапазоном OpenSearch `long` ([D16], [C6]).
- `duration_ns` — `long`; `kind`, `status_code`, `flags` — целочисленные типы; времена Kafka — `date`/`epoch_millis`, `start_time`/`end_time` — `date_nanos` ([D18]).
- Searchable `key` и `value` остаются каноническим текстом текущего `IngestBatchBuilder`; `keyword` без normalizer даёт точное case-sensitive совпадение ([D16], [C5]).
- Произвольные OTLP `attributes`, `events`, `links`, `scope_attributes` сохраняются в исходном `_source`, но не индексируются. Корневой `dynamic:strict` отлавливает ошибки схемы, у произвольных JSON-объектов — `dynamic:false`, чтобы ключи пользователей не создавали mapping explosion ([D14]).
- Derived source не использовать: требуется исходный JSON без восстановления, сортировки или удаления повторов.

### ADR-OS-08 — Обычный retention удаляет целые бакеты

`OpenSearchIndexMaintainer` заменяет `PartitionMaintainer`:

- вычисляет те же `expiryBoundary`, `coverUntil`, `dropBoundary` через `RetentionWindow`;
- создаёт отсутствующие span/attribute/resource индексы до `coverUntil`, добавляет read-alias’ы и проверяет mappings;
- сначала убирает истёкшие индексы из alias’ов, затем удаляет concrete indices; повтор безопасен при частичном сбое;
- не создаёт старый индекс автоматически после его удаления. Если гонка записи/удаления вернула `index_not_found`, пакет повторяется и запись переклассифицируется как expired;
- публикует аналоги `tcs.partitions.ahead/dropped`, число backing indices, ошибки provisioning и возраст самого старого бакета ([C5], [D20]).

Ресурсы копируются на бакет, а не остаются глобальными: это исключает и «осиротевшие» ресурсы, и гонку глобального `last_seen_at`. Дубликат ресурса раз в 10 минут — осознанная плата за согласованный retention.

### ADR-OS-09 — Важные трейсы удаляются под per-trace состоянием

Important children содержат `trace_id`, но не самостоятельный срок. Registry — источник `expiresAt`:

1. Cleanup выбирает небольшую страницу expired registry по `(expiresAt,traceId)`.
2. CAS переводит registry в `DELETING` с уникальным token. Writer при `DELETING` не добавляет children и заставляет пакет повториться/перечитать состояние.
3. `delete_by_query` удаляет attributes, spans и resources с `routing=traceId`; registry удаляется последним тем же CAS/token.
4. Частичный сбой повторяется; чтение не показывает registry `DELETING` или expired, поэтому осиротевшие children невидимы.
5. Новое совпадение правила обновляет срок только registry, массовый `update_by_query` по children не нужен.

`delete_by_query` выбран для ограниченных important-индексов, а не для горячего retention. Он не откатывает уже удалённые документы, поэтому порядок и состояние обязательны; conflicts не скрываются через `conflicts=proceed` ([D8], [C7]).

### ADR-OS-10 — Настройки: один документ, CAS, никакой SQL-ревизии на пути корректности

Правило/виджет и все критерии хранятся одним документом. `findById` использует real-time GET, update/delete — `if_seq_no + if_primary_term`, доменная `version` по-прежнему проверяется отдельно ([D1], [D10], [C7]). Мутации завершаются `refresh=wait_for`, чтобы последующий поиск списка увидел их.

Глобальная `runtime_settings_revision` в новой схеме отсутствует: пара «правило + revision» не была бы атомарной. `ImportantRulesCache` перечитывает короткий список правил на каждый ingest batch в одном PIT. После профилирования допускается TTL либо content-fingerprint по полному списку с повторной сверкой после загрузки, но не отдельная неатомарная revision-запись. Исходный вариант выбран потому, что число правил мало и корректность важнее экономии одного запроса.

### ADR-OS-11 — Проекция операций: CAS, tombstone, fencing

Один документ `tc-operation-v1` содержит `definition`, `generation/fingerprint`, агрегаты, `members[]`, `correlations[]`, `primary_values[]`, `important_expires_at` и `mergedInto`. Members/correlations — `nested`, чтобы `(key,value)` и другие поля относились к одному элементу ([D6]).

Алгоритм merge:

1. Найти affected operations по любой correlation или trigger member.
2. Прочитать документы с `_seq_no/_primary_term`, выбрать минимальный UUID winner.
3. В Java объединить множества members/correlations, пересчитать primary values и агрегаты.
4. CAS-записать winner с текущим fencing token; при 409 заново прочитать и повторить merge.
5. CAS-превратить losers в tombstone `mergedInto=winner`; удалять tombstone только после истечения читательского grace-period.
6. Чтение по correlation/member разрешает цепочку tombstone до winner и дедуплицирует результат.

Work request использует `pending=true/false`, версии и `last_requested_at`. Upsert всегда ставит `pending=true`; `markProcessed` меняет его только при совпадении захваченной `request_version`. Поэтому не требуется сравнение двух полей в query DSL ([C9]).

Advisory lock заменяется lease-документом: CAS на захват/продление, монотонно растущий fencing token, запись token в operation/work/checkpoint. Старый владелец с меньшим token не может перезаписать документ нового владельца. При смене fingerprint checkpoint сначала получает новую generation; только затем старые operations удаляются пагинированно, а живые trace ID ставятся в очередь. Checkpoint, как и сейчас, не служит high-water mark для пропуска pending-работы ([C8], [C9], [D1]).

### ADR-OS-12 — Аналитика только точными сканированиями

- Для summaries страницы ≤100 trace ID используется `terms` по этим ID с `min/start`, `max/end`, `filter errors`, `terms services`, `top_hits root`. Проверяются `sum_other_doc_count=0` и отсутствие ошибок buckets; одного `cardinality` недостаточно ([D15], [D23]).
- Полный trace scalar/group — потоковый обход composite trace ID с пакетным вычислением ошибок и дедупликацией `(traceId,groupValue)` в Java. Это дороже одной приближённой агрегации, но соответствует текущему SQL.
- Operation scalar/group читает один документ на операцию и пакетно связывает members с attribute streams. Пустые критерии используют диапазон `started_at`, непустые — пересечение trace ID из [C6].
- Attribute keys/values — composite по `key`/`value` с `after`, `prefix` только для values autocomplete; `terms(size=N)` без проверки `sum_other_doc_count` запрещён.
- `important_expires_at` в operation — кандидатский фильтр. Перед возвратом страницы адаптер проверяет живые important registry, сохраняя текущее правило «expired не возвращается даже до cleanup».

Если точный full-scan не укладывается в NFR, сначала меняются routing, бакеты, page size и представление проекции. Приближённые счётчики или скрытое ограничение результата не являются допустимой оптимизацией.

---

## 5. Целевые индексы

| Индекс/alias | Назначение и ключевые поля | Retention |
|---|---|---|
| `tc-span-v1-*` / `tc-span-read-v1` | Полный спан, `trace_id`, `span_id`, `received_at`, `start_time`, `end_time`, `resource_hash`, `content_hash` | Удаление временного бакета |
| `tc-attribute-v1-*` / `tc-attribute-read-v1` | `key`, `value`, `trace_id`, `span_id`, `received_at`, `start_time` | Удаление того же бакета |
| `tc-resource-v1-*` / `tc-resource-read-v1` | `resource_hash`, schema URL, исходные attributes | Удаление того же бакета |
| `tc-important-span-v1` | Полная копия спана, `trace_id` | По registry `DELETING` |
| `tc-important-attribute-v1` | Долговременные searchable-значения | По registry `DELETING` |
| `tc-important-resource-v1` | Ресурс на `(traceId,resourceHash)` | По registry `DELETING` |
| `tc-important-registry-v1` | Первый/последний приём, expiry, errors, rule matches, state | После children |
| `tc-settings-v1` | Виджеты и правила с критериями | По API delete |
| `tc-operation-v1` | Агрегат, members, correlations, expiry-кандидат, tombstone | Projector cleanup |
| `tc-operation-work-v1` | Версии, `pending`, `last_requested_at`, token | Completed cleanup |
| `tc-operation-checkpoint-v1` | Definition fingerprint/generation и текущая позиция метрик | По definition |
| `tc-lease-v1` | Owner, expiry, fencing token | Lease expiry + CAS |

Общие правила: `_source=true`, строгая версионированная схема `schema_version`, routing по `trace_id` для span/attribute/important, routing по `resource_hash` для resource. Для MVP во всех индексах `number_of_shards=1` и `number_of_replicas=0`; это явная конфигурация provisioning, а не предполагаемая production-топология.

---

## 6. Пошаговый план реализации

Каждая задача выполняется полностью вместе с тестами. Переход запрещён при красных тестах, незакрытых замечаниях ревью или несоответствии плана фактической реализации. Новые пункты помечать `[+]`, блокеры — `[!]`; план обновлять при изменении решений.

### Phase 0 — Контракт, совместимость и доказательство ёмкости

#### Task 0.1 — Зафиксировать эталонное поведение PostgreSQL

**Files:**
- Create: `tcs-v2/tc-query-api/src/test/java/ru/aasmc/tracing/collector/query/StorageContractIT.java`
- Create: `tcs-v2/tc-query-api/src/test/resources/storage-contract/golden-dataset.json`
- Create: `tcs-v2/tc-query-api/src/test/resources/storage-contract/expected/`
- Modify: `tcs-v2/tc-persistence/src/test/java/ru/aasmc/tracing/collector/persistence/AttributeSearchRepositoryIT.java`
- Modify: `tcs-v2/tc-persistence/src/test/java/ru/aasmc/tracing/collector/persistence/JdbcOperationProjectionRepositoryIT.java`

- [x] Собрать одну версионируемую golden-фикстуру: разделённый трейс, повтор записи, разные searchable-типы, критерии на разных спанах, одинаковые микросекунды, unsigned ID, поздние спаны, expiry, merge двух операций и multi-value groups.
- [x] Покрыть все эндпоинты из OpenAPI: первую/следующую страницы, пустые результаты, дедупликацию критериев, ошибки версии настроек, `dataAsOf`, overflow groups и отсутствие ресурса.
- [x] Зафиксировать точные ожидаемые JSON-поля и порядок, а не только HTTP 200; для expiry использовать `MutableClock`.
- [x] Добавить негативные сценарии: недоступное хранилище, timeout, частичный shard failure для будущего адаптера, повтор после частичной записи.
- [x] Запустить `mvn verify -pl tc-persistence,tc-query-api -am`; зелёный PostgreSQL baseline обязателен.

#### Task 0.2 — Выполнить технические spike’и OpenSearch

**Files:**
- Create: `tcs-v2/tc-opensearch/pom.xml`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/spike/OpenSearchCompatibilityIT.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/spike/CompositeCursorIT.java`
- Create: `agent/orchestration/reports/opensearch-compatibility-spike.md`

- [x] Подключить сервер 3.10.1 и клиент 3.11.0 без изменения production-кода; проверить multi-release JAR, dependency tree Jackson 2/3 и Java 25, используя Jackson 3 mapper.
- [x] Дополнительно проверить `spring-data-opensearch-starter` 3.1.5 как кандидата только для auto-configuration native `OpenSearchClient`: Spring Boot 4.1, отсутствие deprecated RestHighLevelClient, сохранение Jackson 3 и ApacheHttpClient5Transport; Spring Data repositories в адаптерах не использовать.
- [x] Проверить create/get/bulk/update/delete, NDJSON размером до предельного бакета, детерминированный 409, `if_seq_no/if_primary_term`, routing и `wait_for_active_shards=1` для MVP.
- [x] Подтвердить тестом, что composite cursor отдаёт точный `trace_id DESC`, `after_key` работает, а pipeline `bucket_selector` для решения не используется.
- [x] Проверить PIT на нескольких alias’ах, `allow_partial_pit_creation=false`, удаление PIT и поведение при удалении индекса во время чтения.
- [x] Проверить `date_nanos`, hex-порядок идентификаторов, `dynamic:false` на произвольном JSON и сохранность int64/double/NaN/kvlist/bytes.
- [x] Записать в отчёт фактические результаты, включая отсутствие официально заявленного JDK 25; при неуспехе остановить внедрение до выбора поддерживаемого транспорта.

#### Task 0.3 — Отложено для MVP по указанию пользователя

- [!] Нагрузочные профили S/M, двухчасовой пик, сравнение shards/codec, потеря узла и production sizing не выполняются и не блокируют реализацию функционального демо.
- [!] Созданный исследовательский benchmark harness не входит в MVP и не используется как evidence готовности. Локальные калибровки не являются приёмкой производительности.
- [x] Для MVP выбраны один экземпляр OpenSearch, один primary shard и ноль реплик; функциональные параметры Bulk/refresh проверяются только небольшими integration-тестами и демо без нагрузки.

### Phase 1 — Инфраструктура адаптеров и схема

#### Task 1.1 — Добавить модуль и подключить единственный backend

**Files:**
- Modify: `tcs-v2/pom.xml`
- Modify: `tcs-v2/tc-ingester/pom.xml`
- Modify: `tcs-v2/tc-query-api/pom.xml`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/OpenSearchProperties.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/OpenSearchClientConfiguration.java`
- Modify: `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/IngesterApplication.java`
- Modify: `tcs-v2/tc-query-api/src/main/java/ru/aasmc/tracing/collector/query/QueryApiApplication.java`

- [x] Оставить интерфейсы и row/DTO в `tc-persistence`; OpenSearch-реализации разместить в новом модуле, чтобы не создавать цикл зависимостей.
- [x] Зафиксировать явные `@Import` без `postgresql/opensearch` backend-переключателей. Заменять JDBC-адаптеры на OpenSearch-адаптеры постепенно в Tasks 2–6, а не требовать несуществующие классы уже в этой задаче.
- [x] Создать отдельный OpenSearch client context без `DataSource` и `PlatformTransactionManager`; удаление JDBC из общих конфигураций выполняется после перевода соответствующих срезов и завершается в Phase 8.
- [x] Настроить HTTPS, truststore/hostname verification, секреты, connection/read timeout и пул Apache HttpClient 5; trust-all и зашитые пароли запретить ([D3], [D25]).
- [x] Добавить тесты клиентской конфигурации, health check и ошибки при отсутствии обязательных URI/credentials; ровно один адаптер каждого порта проверять в задаче его подключения.
- [x] Запустить `mvn verify -pl tc-opensearch,tc-ingester,tc-query-api -am`.

#### Task 1.2 — Расширить Testcontainers

**Files:**
- Modify: `tcs-v2/tc-test-infra/pom.xml`
- Modify: `tcs-v2/tc-test-infra/src/main/java/ru/aasmc/tracing/testinfra/TcContainers.java`
- Modify: `tcs-v2/tc-test-infra/src/main/java/ru/aasmc/tracing/testinfra/TcContainersConfiguration.java`
- Create: `tcs-v2/tc-test-infra/src/main/java/ru/aasmc/tracing/testinfra/OpenSearchProbe.java`
- Modify: `tcs-v2/pom.xml`

- [x] Добавить официальный Testcontainers OpenSearch module и свойство `tc.image.opensearch=opensearchproject/opensearch:3.10.1`; не подменять сервер Elasticsearch-образом ([D26]).
- [x] Запускать один переиспользуемый контейнер на JVM с отдельным `REUSE_LABEL`, без security только в test profile; production-like TLS-сценарии оставить отдельными.
- [x] Реализовать probe для templates/indices/count/get/search/PIT/tasks и удаления тестовых alias’ов; тесты не должны зависеть от порядка классов.
- [x] Добавить fixture reset по префиксу `tc-test-*`, не затрагивающий общий PostgreSQL/Kafka.
- [x] Проверить параллельный и повторный запуски `mvn verify -pl tc-test-infra -am`, включая отсутствие индексов предыдущего теста.

#### Task 1.3 — Создать версионированный provisioning

**Files:**
- Create: `tcs-v2/tc-opensearch/src/main/resources/opensearch/templates/span-v1.json`
- Create: `tcs-v2/tc-opensearch/src/main/resources/opensearch/templates/attribute-v1.json`
- Create: `tcs-v2/tc-opensearch/src/main/resources/opensearch/templates/` (12 versioned templates)
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/schema/OpenSearchSchemaProvisioner.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/schema/IndexNames.java`
- Create: `tcs-v2/tc-opensearch-migrator/pom.xml`
- Create: `tcs-v2/tc-opensearch-migrator/src/main/java/ru/aasmc/tracing/collector/opensearch/migrator/OpenSearchMigratorApplication.java`
- Create: `tcs-v2/tc-opensearch-migrator/src/main/resources/application.yaml`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/schema/OpenSearchSchemaProvisionerIT.java`

- [x] Реализовать детерминированные имена бакетов в UTC и round-trip `Instant ↔ lower/upper bound`; календарные зоны и DST не участвуют.
- [x] Описать mappings/settings/aliases и `schema_version`; выключить auto-create, задать strict root mapping, source, codecs, refresh и translog durability.
- [x] Provisioner идемпотентно создаёт templates, постоянные индексы и будущие бакеты; существующий несовместимый mapping приводит к ошибке, а не молчаливому обновлению. Stored scripts реализуются вместе с work queue в Phase 6, без заглушек.
- [x] Зафиксировать правило будущих изменений: новая `vN` применяется только к новым индексам; внесение изменений в уже созданный mapping без отдельного плана запрещено. Перенос существующих данных этим пунктом не выполняется.
- [x] Добавить тесты повторного provisioning, конфликта шаблона, отсутствующего бакета, атомарного add/remove alias и запрета записи в неверный concrete index ([D19], [D20]).
- [x] Запустить новый provisioning-job дважды и полный `mvn verify -pl tc-opensearch-migrator,tc-opensearch -am`.

### Phase 2 — Обычная запись и retention

#### Task 2.1 — Реализовать документный кодек

**Files:**
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/codec/SpanDocument.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/codec/AttributeDocument.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/codec/ResourceDocument.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/codec/OpenSearchDocumentMapper.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/codec/DocumentIds.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/codec/OpenSearchDocumentMapperIT.java`

- [x] Сохранить все поля `SpanRow`, `AttributeRow`, `ResourceRow`, включая JSON без потери типов, и добавить `end_time`, `schema_version`, `content_hash`.
- [x] Реализовать unsigned hex и обратное преобразование в доменные `TraceId`, `SpanId`, `ResourceHash` без изменения публичных DTO.
- [x] Реализовать ID из ADR-OS-03 и canonical content hash; не включать технические `_seq_no`, `_version`, PIT или служебное время записи.
- [x] Проверить round-trip всех `EncodingsIT`, границы int64, отрицательные span/resource long, 512-byte ID limit и детерминированность сериализации.
- [x] Запустить codec tests и существующие `mvn verify -pl tc-persistence,tc-opensearch -am`.

#### Task 2.2 — Реализовать Bulk writer

**Files:**
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/write/OpenSearchBulkExecutor.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/write/OpenSearchSpanBatchWriter.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/write/BulkFailure.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/write/OpenSearchSpanBatchWriterIT.java`
- Modify: `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/IngestService.java`
- Modify: `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/kafka/OtlpRecordListener.java`

- [x] Разбивать пакет по concrete index/bytes/actions, сохранять порядок ресурсы → спаны → атрибуты и применять routing.
- [x] Проверять каждый item; реализовать классификацию retriable/non-retriable, bounded exponential backoff + jitter и подробные метрики без payload/PII.
- [x] При 409 выполнить real-time GET и сравнить content hash; любое различие — ошибка пакета.
- [x] Убрать зависимость успеха ingest от `@Transactional` для OpenSearch: результат возвращается только после полного writer/important/work success; Kafka `AckMode.BATCH` остаётся.
- [x] Проверить сбой после каждого подпакета, повтор всего batch, mapping 400, 429/503, timeout, потерю соединения после acknowledge и неизменность offsets при неуспехе.
- [x] Прогнать ingest integration tests на OpenSearch и `mvn verify -pl tc-ingester -am`.

#### Task 2.3 — Заменить обслуживание партиций на обслуживание индексов

**Files:**
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/schema/OpenSearchIndexRepository.java`
- Create: `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/partition/OpenSearchIndexMaintainer.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/schema/OpenSearchIndexRepositoryIT.java`
- Modify: `tcs-v2/tc-ingester/src/test/java/ru/aasmc/tracing/collector/ingest/SchedulerIT.java`
- Modify: `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/IngesterConfiguration.java`

- [x] Реализовать ensure/list/add-alias/remove-alias/delete по правилам ADR-OS-08 и существующий интерфейс запуска при старте/по расписанию.
- [x] Координировать maintenance lease’ем; при потере lease прекратить destructive step, повторный цикл безопасен.
- [x] Проверить создание будущих бакетов, удаление на границе, сохранение важных индексов, гонку старой записи и повтор после частичного удаления трёх семейств.
- [x] Проверить отсутствие авто-создания удалённого бакета и корректность `coveredUntil` независимо от порядка тестов.
- [x] Проверить shortened retention на малом реальном OpenSearch integration-наборе и запустить `mvn verify -pl tc-ingester,tc-opensearch -am`; Compose-проверка относится к deployment-фазе MVP.

### Phase 3 — Чтение трейсов и поиск

#### Task 3.1 — Реализовать базовый query execution и read session

**Files:**
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/query/OpenSearchQueryExecutor.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/query/OpenSearchReadSession.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/query/OpenSearchQueryExceptionTranslator.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/query/OpenSearchQueryExecutorIT.java`
- Modify: `tcs-v2/tc-query-api/src/main/java/ru/aasmc/tracing/collector/query/QueryTransactions.java`

- [x] Реализовать PIT lifecycle, server/client timeout и строгую проверку ответа по ADR-OS-06.
- [x] Убрать обязательный JDBC из OpenSearch-контекста: ordinary query services зависят от нового execution/read-session API; оставшиеся JDBC-срезы переводятся в своих фазах.
- [x] Проверить закрытие PIT при успехе, ошибке и timeout; запретить partial pit/search и незавершённые shard’ы.
- [x] Проверить преобразование в текущие `ProblemDetail` и отсутствие изменения OpenAPI.
- [x] Запустить `QueryTimeoutIT`, `ProblemDetailIT` и новые OpenSearch failure tests.

#### Task 3.2 — Перенести trace/span readers и summaries

**Files:**
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/query/OpenSearchTraceReader.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/query/OpenSearchTraceSummaryRepository.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/query/OpenSearchTraceAttributeLinks.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/query/OpenSearchTraceReaderIT.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/query/OpenSearchTraceSummaryRepositoryIT.java`

- [x] Trace by id: search по `trace_id`, `received_at >= receivedFrom`, sort `(start_time,span_id)` и search_after до лимита 10 000; ресурсы читать только из бакетов найденных спанов. В PIT не сериализуется routing (ограничение OpenSearch 3.10), realtime GET/write/CAS routing сохраняется.
- [x] Span by id: exact keyword query, `(start_time DESC,trace_id DESC)` tie-break и существующий limit.
- [x] Summary: точные агрегации по странице ID, root selection «сначала без родителя, затем start/unsigned span id», count/errors/services/end без приближений.
- [x] Attribute links: exact pairs и trace ID для `OperationLinker`, source filtering только нужных полей, отсутствие N+1 по страницам.
- [x] Прогнать общие `TraceReaderIT`, `TraceSummaryRepositoryIT`, `TraceAttributeLinksIT` и golden trace assembly на OpenSearch.

#### Task 3.3 — Перенести attribute search и autocomplete

**Files:**
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/query/TraceIdCursorStream.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/query/IntersectingTraceIdStream.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/query/OpenSearchAttributeSearchRepository.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/query/OpenSearchAttributeKeyRepository.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/query/IntersectingTraceIdStreamIT.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/query/OpenSearchAttributeSearchRepositoryIT.java`

- [x] Реализовать алгоритм ADR-OS-05, включая границы `[from,to)`, `receivedFrom`, повторные критерии и cursor из API.
- [x] Ограничить concurrency числом доступных query permits, не открывая до восьми неограниченных запросов на каждый пользовательский поиск.
- [x] Реализовать exact composite keys/values, prefix autocomplete и определение переполнения лимита через `limit+1`.
- [x] Проверить непересекающиеся потоки, истощение одного потока, страницу ровно `size`, 8 критериев, одинаковые пары, late spans и 100 страниц без дублей.
- [x] Прогнать общие `AttributeSearchRepositoryIT`, `AttributeKeyRepositoryIT`, `AttributeSearchIT` и storage contract.

### Phase 4 — Важные трейсы

#### Task 4.1 — Реализовать registry и копирование

**Files:**
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/important/OpenSearchImportantTraceWriter.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/important/OpenSearchImportantTraceMetadataRepository.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/important/OpenSearchImportantTraceWriterIT.java`
- Modify: `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/important/ImportantTraceIngest.java`

- [x] Сохранять registry, nested rule matches и important copies идемпотентно; expiry продлевается только новым `(traceId,ruleId)`, повтор Kafka его не двигает.
- [x] Не полагаться на неосвежённый search текущего пакета: stats/copies либо собирать из batch + предыдущего состояния, либо явно refresh только затронутые бакеты на ветке new important.
- [x] Сохранять `firstReceivedAt=min`, `lastReceivedAt=max`, `hasErrors=OR`, `expiresAt=max` только от реально новых правил.
- [x] Реализовать find matching IDs через тот же потоковый intersection и backfill cursor по `traceId`.
- [x] Проверить новый/уже важный трейс, поздний спан после ordinary expiry, новое/повторное правило, изменение retention и сбой между ordinary и important bulk.

#### Task 4.2 — Перенести important readers/search

**Files:**
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/important/OpenSearchImportantTraceReader.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/important/OpenSearchImportantTraceSearchRepository.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/important/ImportantTraceReadRepositoriesIT.java`

- [x] Использовать registry как обязательный фильтр `expiresAt>now`, времени, rule, errors; children без живого registry невидимы.
- [x] Объединить registry cursor и attribute cursors тем же intersection; stats без критериев считать по одному registry-документу на трейс, с критериями — полным потоком.
- [x] Сохранить существующую маршрутизацию ordinary → important и поведение после ordinary expiry.
- [x] Проверить первую/следующую страницы, пустые критерии, stats, expired/DELETING, частично удалённые children и важный ресурс.
- [x] Прогнать общие `ImportantTraceReadRepositoriesIT`, `ImportantTraceControllerIT`, `QuerySnapshotIT` на OpenSearch.

#### Task 4.3 — Реализовать безопасный cleanup и штатное дозаполнение важных трейсов

**Files:**
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/important/OpenSearchImportantTraceMaintenanceRepository.java`
- Modify: `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/important/ImportantTraceMaintenance.java`
- Modify: `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/important/ImportantBackfill.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/important/OpenSearchImportantCleanupIT.java`

- [x] Реализовать состояние и порядок ADR-OS-09, bounded delete tasks, проверку version conflicts/failures и мониторинг task ID.
- [x] Не применять `conflicts=proceed` для сокрытия гонки; writer/cleanup конфликт должен повторять согласованный переход. В OpenSearch 3.10 используется строгий `conflicts=abort`.
- [x] Сделать повторный backfill идемпотентным и ограничить его concurrency, чтобы он не конкурировал с интерактивными запросами.
- [x] Проверить удаление каждого family по очереди, сбой после children, продление во время cleanup и повторный запуск.
- [x] Проверить сокращённый ordinary+important retention на малом реальном integration-наборе; `deploy/demo/retention/run-important-retention.sh` запускается в deployment-фазе MVP.

### Phase 5 — Настройки

#### Task 5.1 — Перенести правила, виджеты и снимок кэша

**Files:**
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/settings/OpenSearchImportantRuleRepository.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/settings/OpenSearchAnalyticsWidgetRepository.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/settings/ImportantRulesSnapshotStrategy.java`
- Modify: `tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/important/ImportantRulesCache.java`
- Modify: `tcs-v2/tc-query-api/src/main/java/ru/aasmc/tracing/collector/query/ImportantRuleSettingsService.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/settings/OpenSearchSettingsRepositoriesIT.java`

- [x] Сохранять критерии и порядок в одном документе; create только через `create`, update/delete через CAS и текущую доменную версию.
- [x] Убрать из `ImportantRuleSettingsService` `RuntimeSettingsRevisionRepository` и вызовы `increment()`; после каждой успешной OpenSearch-мутации использовать `refresh=wait_for`.
- [x] Разнести ошибки 404/409/доступности в существующие `QueryErrorCode`, не превращая недоступность в конфликт версии.
- [x] Удалить revision-стратегию из алгоритма кэша и реализовать согласованное чтение полного списка OpenSearch по ADR-OS-10.
- [x] Сохранить поведение «изменение виджета не влияет на правила» и правило «изменение retention не пересчитывает старые expiry».
- [x] Проверить конкурентные update/delete, create с дублем ID, refresh списка, конкурентное изменение во время загрузки и чтение настроек ingester’ом.
- [x] Прогнать `SettingsRepositoriesIT`, `SettingsServicesIT`, `SettingsControllerIT` на OpenSearch.

### Phase 6 — Операции и аналитика

#### Task 6.1 — Перенести work queue и координацию

**Files:**
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/operation/OpenSearchOperationWorkRequestRepository.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/operation/OpenSearchLeaseRepository.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/operation/OpenSearchOperationWorkRequestRepositoryIT.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/operation/OpenSearchLeaseRepositoryIT.java`

- [x] Реализовать versioned upsert/CAS версии и pending без заглушек scripts, sorted pending stream и CAS `markProcessed` по захваченной версии.
- [x] Реализовать acquire/renew/release lease, монотонный fencing token и отказ записи старого владельца; release сохраняет expired snapshot истории.
- [x] Проверить конкурентный request во время project, повтор после processed, expiry lease, split-brain двух scheduler’ов и долгий stop-the-world pause.
- [x] Прогнать `OperationProjectorIT` с двумя экземплярами и неизменным числом логических обработок.

#### Task 6.2 — Перенести projection, merge и cleanup

**Files:**
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/operation/OpenSearchOperationProjectionRepository.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/operation/OpenSearchImportantOperationRepository.java`
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/operation/OpenSearchOperationProjectionRepositoryIT.java`
- Modify: `tcs-v2/tc-query-api/src/main/java/ru/aasmc/tracing/collector/query/OperationProjector.java`

- [x] Реализовать merge/tombstone/CAS из ADR-OS-11, множественные primary values, truncated pruning и OR-семантику errors.
- [x] Убрать предположение о `REPEATABLE READ` из projector: каждая итерация повторяет чтение при конфликте; work не считается processed до всех definitions.
- [x] Реализовать generation/fingerprint reset и requeue объединённого живого ordinary + unexpired important множества без полного неограниченного `terms`.
- [x] Реализовать important operations cursor `(startedAt,id)`, candidate expiry + registry verification и cleanup обычных/важных операций.
- [x] Проверить merge цепочки, повтор после winner до tombstone, чтение во время merge, конфликт CAS, смену definition, expired member и важный member после ordinary expiry.
- [x] Прогнать общие `OperationProjectionRepositoryIT`, `OperationProjectorIT`, `ImportantOperationControllerIT`, `BusinessOperationServiceIT`.

#### Task 6.3 — Перенести analytics repository

**Files:**
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/query/OpenSearchAnalyticsRepository.java`
- Create: `tcs-v2/tc-opensearch/src/main/java/ru/aasmc/tracing/collector/opensearch/query/TraceIdCursorStream.java` и связанные exact streams
- Create: `tcs-v2/tc-opensearch/src/test/java/ru/aasmc/tracing/collector/opensearch/query/OpenSearchAnalyticsRepositoryIT.java`

- [x] Реализовать scalar/groups для traces/operations по ADR-OS-12 с дедупликацией entity/value и текущим правилом окна.
- [x] Сохранить лимит 21 bucket для обнаружения overflow и сортировку `(count DESC,value)`.
- [x] Проверить пустые/непустые критерии, разные спаны одного трейса, multi-value traces/operations, errors, definition и important окна.
- [x] Проверить отсутствие `cardinality`, непроверенных `terms`, частичных ответов и превышения query deadline; добавить ArchUnit/статический запрет опасных builders.
- [x] Прогнать `JdbcAnalyticsRepositoryIT` как общий контракт для нового адаптера, `AnalyticsControllerIT`, `AnalyticsTimeoutIT`; live analytics demo выполняется в deployment-фазе MVP.

### Phase 7 — Первое развёртывание и приёмка

#### Task 7.1 — Заменить PostgreSQL на OpenSearch в новом Compose

**Files:**
- Modify: `docker-compose.yml`
- Create: `deploy/opensearch/opensearch.yml`
- Create: `deploy/opensearch/security/roles.yml`
- Modify: `start-demo.sh`
- Modify: `deploy/demo/verify/live_smoke.py`
- Modify: `deploy/demo/analytics/docker-compose.analytics.yml`
- Modify: `deploy/demo/retention/docker-compose.retention.yml`
- Modify: `deploy/demo/retention/docker-compose.important-retention.yml`

- [ ] Добавить зафиксированный OpenSearch 3.10.1, новый пустой persistent volume, healthcheck, resource limits и `tc-opensearch-migrator`; убрать PostgreSQL и старый migrator из зависимостей сервисов.
- [ ] Назначить роли по префиксам: ingester write/maintenance только своих индексов, query read/PIT, migrator templates/aliases/snapshots, отдельный backup principal; включить TLS и hostname verification в production profile ([D25], [D27]).
- [ ] Запустить один `tc-ingester` с существующей группой `tc-ingester` и OpenSearch writer; никакого второго shadow-consumer или второй записи не создавать.
- [ ] Создать правила и виджеты заново через `demo-settings-init`, затем проверить весь live workflow, analytics и important retention на данных, появившихся после запуска.
- [ ] Проверить `docker compose config`, Python contract tests и реальный `./start-demo.sh` после удаления старого application state из тестового проекта без чтения PostgreSQL.

#### Task 7.2 — Провести полную приёмку первого внедрения

**Files:**
- Create: `deploy/opensearch/verify/check-acceptance.sh`
- Create: `deploy/opensearch/verify/restore-drill.sh`
- Create: `agent/orchestration/reports/opensearch-implementation-acceptance.md`

- [ ] Запустить `mvn verify` для всего реактора, UI unit/typecheck/build и Python tests; подтвердить все требования §2.1.
- [ ] Повторить профиль M уже на конечной конфигурации и проверить §2.4 без сравнения с PostgreSQL: источником ожиданий служат contract fixtures и независимый подсчёт входных Kafka-записей.
- [ ] Проверить потерю data-узла, rolling restart, недоступность OpenSearch, retry после частичного Bulk, удаление бакета и восстановление consumer с прежних offsets.
- [ ] Проверить shortened ordinary/important retention, projector queue drain, отсутствие ошибок lease/CAS и корректное удаление children.
- [ ] Создать snapshot, восстановить его на отдельный кластер той же версии и прогнать golden API; сохранить evidence и длительность восстановления.
- [ ] Зафиксировать ACCEPT только после выполнения всех проверок; незапущенные или пропущенные проверки не считать успешными.

### Phase 8 — Удаление PostgreSQL и завершение

#### Task 8.1 — Удалить JDBC-путь из кода и тестов

**Files:**
- Modify: `tcs-v2/pom.xml`
- Modify: `tcs-v2/tc-persistence/pom.xml`
- Modify: `tcs-v2/tc-ingester/pom.xml`
- Modify: `tcs-v2/tc-query-api/pom.xml`
- Modify: `tcs-v2/tc-test-infra/pom.xml`
- Remove: `tcs-v2/tc-schema-changelog/`
- Remove: `tcs-v2/tc-schema-migrator/`
- Modify: `docker-compose.yml`
- Modify: `deploy/demo/retention/docker-compose.*.yml`

- [ ] Подтвердить ACCEPT первого OpenSearch-развёртывания; никакого переноса или обратной синхронизации данных перед удалением не выполнять.
- [ ] Удалить JDBC adapters, PostgreSQL/Testcontainers/Liquibase dependencies, datasource/fallback/transaction configuration и SQL-specific error handling; доменные порты и переведённые общие контрактные тесты сохранить.
- [ ] Удалить PostgreSQL services и объявления новых volumes из Compose; ранее созданные внешние backup и локальные volumes не уничтожать этим изменением.
- [ ] Проверить `mvn dependency:tree`, отсутствие `javax.sql`, PostgreSQL driver, Liquibase и `DataSource` в runtime classpath; оставшийся `RuntimeSettingsRevisionRepository` удалить вместе с JDBC-стратегией.
- [ ] Повторно запустить полный набор проверок и `./start-demo.sh` с нуля после удаления старого кода.

#### Task 8.2 — Обновить документацию и базу знаний

**Files:**
- Modify: `README.md`
- Modify: `CLAUDE.md`
- Modify: `agent/design-v2/README.md`
- Modify: `agent/design-v2/01-technology-overview.md`
- Modify: `agent/design-v2/02-high-level-design.md`
- Modify: `agent/design-v2/03-low-level-design.md`
- Modify: `agent/design-v2/04-storage-design.md`
- Modify: `agent/design-v2/08-er-diagrams.md`
- Modify: `docs/knowledge-base/index.html`
- Create: `deploy/opensearch/runbook.md`

- [ ] Заменить описание партиций/SQL/transactions/replica datasource на фактические индексы, PIT, Bulk, CAS, retention и snapshot recovery; не оставлять утверждение «PostgreSQL является базой v2».
- [ ] Явно указать, что OpenSearch-реализация начата с пустого хранилища и не содержит переноса PostgreSQL-данных.
- [ ] Описать конфигурацию TLS/RBAC, shard sizing, метрики, алерты, backup/restore и ограничения NRT; runbook не должен содержать backfill/shadow/reverse export.
- [ ] Обновить базу знаний по фактическим потокам и проверить desktop/mobile, якоря и отсутствие JS-ошибок.
- [ ] Проверить все локальные Markdown-ссылки, `git diff --check` и соответствие итогового кода этому плану.
- [ ] После независимой приёмки перенести статус документа в «завершено» и отметить только действительно проверенные пункты `[x]`.

---

## 7. Эксплуатационный runbook в сжатом виде

### 7.1 Последовательность первого запуска

```text
Apply versioned OpenSearch templates and stored scripts
  → create empty permanent indexes and future time buckets
  → start OpenSearch ingester and query API
  → initialize demo rules/widgets through the existing admin API
  → ingest new Kafka records
  → run contract, analytics, important-retention and UI checks
  → run profile M and failure/restore drills
  → accept the OpenSearch-only deployment
  → remove legacy JDBC/PostgreSQL code and new-deployment references
```

### 7.2 Обязательные наблюдаемые сигналы

- Kafka consumer lag и время от record timestamp до searchable.
- Bulk throughput, bytes/actions, item failure по типу, retries, 409 mismatch, `wait_for_active_shards` timeout.
- Query latency по репозиторию, composite pages/request, PIT open/current/creation failures, timeout/partial counters.
- Cluster health, unassigned shards, heap/GC, circuit breakers, indexing/search thread pools, merges, disk watermarks, translog size ([D17], [D28]).
- Число бакетов и покрытие вперёд, retention delete failures, important registry `DELETING` age, orphaned children.
- Projector pending, oldest `last_requested_at`, CAS conflicts, lease owner/token age, tombstone count, analytics exact scan pages.
- Snapshot status, restore duration и результат golden API после восстановления.

### 7.3 Резервное копирование и восстановление

- Использовать только Snapshot API/репозиторий, не копировать data directories узлов. Snapshot инкрементален, но не является мгновенной общей точкой всех shard’ов; после восстановления обязательна проверка содержимого через golden API ([D9]).
- Настроить репозиторий на каждую major-версию, расписание, retention и отдельные права `manage_snapshots`.
- Регулярно восстанавливать на отдельный кластер той же версии, затем применять templates/ISM в требуемом порядке и проверять данные, а не только факт `SUCCESS`.
- Не включать `.opendistro_security` в обычный restore; роли и маппинги восстанавливать отдельным reviewed-процессом ([D9]).

---

## 8. Основные риски и способ их закрытия

| Риск | Почему нельзя игнорировать | Обязательная защита |
|---|---|---|
| Java 25/Jackson несовместимость | Матрица клиента не заявляет JDK 25 | Phase 0 gate, никакой реализации до подтверждения |
| Частичный Bulk | Документы независимы, offsets могут обогнать данные | Проверка каждого item + retry целого batch + deterministic ID |
| Дубль после rollover | Data stream пишет в текущий backing index | Concrete bucket по `received_at` |
| Неверный AND поиск | Pipeline не работает с composite; `terms` может усечь | K-way cursor intersection + общие contract tests |
| Приближённая аналитика | `cardinality` и top-terms не гарантируют точность | Полные composite streams, проверки остатков |
| Частичный ответ как успех | Search по умолчанию может вернуть partial | Строгий executor + `allow_partial_* = false` |
| Потеря новой работы projector | Нет SQL transaction/advisory lock | Versions + pending + CAS + fencing + повтор |
| Гонка important expiry/copy | Нет FK/cascade | Registry `DELETING`, children first, registry last |
| Mapping explosion | Пользовательские ключи атрибутов | Отдельные attribute documents + `dynamic:false` raw JSON |
| Скрытая зависимость от старых данных | Первое внедрение должно работать без PostgreSQL | Запуск с пустых индексов и без JDBC/volumes как обязательный gate |
| Нехватка ёмкости | Индексные структуры и replicas отличаются от PostgreSQL | Профиль M, 2-часовой пик, измерение полного storage |

---

## 9. Источники

### Официальная документация OpenSearch и исходный код

- **[D1]** [Index Document API — `create`, versioning, `if_seq_no/if_primary_term`, realtime/versioning](https://docs.opensearch.org/latest/api-reference/document-apis/index-document/).
- **[D2]** [Bulk API — независимые элементы, item errors, refresh, active shards, размеры пакетов](https://docs.opensearch.org/latest/api-reference/document-apis/bulk/).
- **[D3]** [OpenSearch Java client — рекомендуемый Apache HttpClient 5 и версии клиента](https://docs.opensearch.org/latest/clients/java/).
- **[D4]** [Data streams — append-only, create-only, текущий backing index, обновление через backing index/query](https://docs.opensearch.org/latest/im-plugin/data-streams/).
- **[D5]** [Composite aggregation — порядок, subaggregations, `after_key`, index sorting](https://docs.opensearch.org/latest/aggregations/bucket/composite/).
- **[D6]** [Nested field type — независимые объекты массива и стоимость nested documents](https://docs.opensearch.org/latest/mappings/supported-field-types/nested/).
- **[D7]** [Update By Query API — конфликты, задачи, throttling](https://docs.opensearch.org/latest/api-reference/document-apis/update-by-query/).
- **[D8]** [Delete By Query API — snapshot, отсутствие rollback, conflicts/slices/tasks](https://docs.opensearch.org/latest/api-reference/document-apis/delete-by-query/).
- **[D9]** [Take and restore snapshots — единственный надёжный backup, ограничения snapshot/restore](https://docs.opensearch.org/latest/tuning-your-cluster/availability-and-recovery/snapshots/snapshot-restore/).
- **[D10]** [Get Document API — real-time GET, routing, `_seq_no/_primary_term`](https://docs.opensearch.org/latest/api-reference/document-apis/get-documents/).
- **[D11]** [Point in Time API — создание, частичные shard’ы, удаление и разрешения](https://docs.opensearch.org/latest/api-reference/search-apis/point-in-time-api/).
- **[D12]** [Pagination — `search_after`, tie-breaker, PIT и стоимость контекстов](https://docs.opensearch.org/latest/search-plugins/searching-data/paginate/).
- **[D13]** [Search API — partial results, timeout, shard counters, точный total](https://docs.opensearch.org/latest/api-reference/search-apis/search/).
- **[D14]** [Dynamic mapping — `strict`, `false`, `strict_allow_templates`](https://docs.opensearch.org/latest/mappings/mapping-parameters/dynamic/).
- **[D15]** [Cardinality aggregation — приближённый HyperLogLog++](https://docs.opensearch.org/latest/aggregations/metric/cardinality/).
- **[D16]** [Keyword field type — точные значения, identifiers, sort/aggregations](https://docs.opensearch.org/latest/mappings/supported-field-types/keyword/).
- **[D17]** [Index settings — refresh, replicas, `translog.durability=request`, merge settings](https://docs.opensearch.org/latest/install-and-configure/configuring-opensearch/index-settings/).
- **[D18]** [Date nanoseconds field type — наносекундное хранение и сортировка](https://docs.opensearch.org/latest/mappings/supported-field-types/date-nanos/).
- **[D19]** [Create or Update Index Template API — version, mappings, settings, aliases](https://docs.opensearch.org/latest/api-reference/index-apis/create-index-template/).
- **[D20]** [Manage Aliases API — атомарные add/remove/remove_index](https://docs.opensearch.org/latest/api-reference/alias/aliases-api/).
- **[D21]** [`opensearch-java` COMPATIBILITY.md — заявленные версии OpenSearch/JDK](https://github.com/opensearch-project/opensearch-java/blob/main/COMPATIBILITY.md).
- **[D22]** [`CompositeAggregationBuilder.bucketCardinality()` — `NONE` и комментарий исходного кода](https://github.com/opensearch-project/OpenSearch/blob/main/server/src/main/java/org/opensearch/search/aggregations/bucket/composite/CompositeAggregationBuilder.java).
- **[D23]** [Terms aggregation — `size`, `shard_size`, ошибки и pagination через composite](https://docs.opensearch.org/latest/aggregations/bucket/terms/).
- **[D24]** [OpenSearch Benchmark — запуск и проверка workload](https://docs.opensearch.org/latest/benchmark/running-workloads/).
- **[D25]** [Configuring TLS certificates — transport/REST TLS, hostname verification](https://docs.opensearch.org/latest/security/configuration/tls/).
- **[D26]** [Testcontainers OpenSearch module — официальный модуль и пример образа](https://testcontainers.com/modules/opensearch/).
- **[D27]** [OpenSearch access control — roles, permissions, backend roles, mappings](https://docs.opensearch.org/latest/security/access-control/index/).
- **[D28]** [Cluster management settings — watermarks, read-only blocks, shard limits](https://docs.opensearch.org/latest/install-and-configure/configuring-opensearch/cluster-settings/).
- **[D29]** [`opensearch-java` 3.11.0 — multi-release JAR с поддержкой Jackson 3 и сохранением JDK 8](https://github.com/opensearch-project/opensearch-java/releases/tag/v3.11.0).

### Исходный код TCS v2

- **[C1]** [`IngestService` — пакет, expiry, DLQ, запись и important в текущей транзакции](../../tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/IngestService.java).
- **[C2]** [`OtlpRecordListener` — фиксация метрик и offsets после возврата слушателя](../../tcs-v2/tc-ingester/src/main/java/ru/aasmc/tracing/collector/ingest/kafka/OtlpRecordListener.java).
- **[C3]** [`tc-query-api.openapi.yaml` — публичный REST-контракт](../../tcs-v2/tc-query-api/src/main/resources/openapi/tc-query-api.openapi.yaml).
- **[C4]** [`JdbcSpanBatchWriter` — атомарная запись, естественные конфликты и work request](../../tcs-v2/tc-persistence/src/main/java/ru/aasmc/tracing/collector/persistence/JdbcSpanBatchWriter.java).
- **[C5]** [`001-data-tables.sql` — ordinary схема, ключи и партиции](../../tcs-v2/tc-schema-changelog/src/main/resources/db/changelog/changes/001-data-tables.sql); [`04-storage-design.md`](04-storage-design.md).
- **[C6]** [`JdbcAttributeSearchRepository` — AND по разным спанам и keyset `trace_id DESC`](../../tcs-v2/tc-persistence/src/main/java/ru/aasmc/tracing/collector/persistence/JdbcAttributeSearchRepository.java).
- **[C7]** [`003-analytics-and-important-traces.sql`](../../tcs-v2/tc-schema-changelog/src/main/resources/db/changelog/changes/003-analytics-and-important-traces.sql) и [`JdbcImportantTraceWriter`](../../tcs-v2/tc-persistence/src/main/java/ru/aasmc/tracing/collector/persistence/JdbcImportantTraceWriter.java).
- **[C8]** [`JdbcOperationProjectionRepository` — блокировки, merge, recompute и cleanup](../../tcs-v2/tc-persistence/src/main/java/ru/aasmc/tracing/collector/persistence/JdbcOperationProjectionRepository.java).
- **[C9]** [`004-operation-work-requests.sql`](../../tcs-v2/tc-schema-changelog/src/main/resources/db/changelog/changes/004-operation-work-requests.sql) и [`JdbcOperationWorkRequestRepository`](../../tcs-v2/tc-persistence/src/main/java/ru/aasmc/tracing/collector/persistence/JdbcOperationWorkRequestRepository.java).
- **[C10]** [`QueryTransactions` — единый `REPEATABLE READ` snapshot и timeout](../../tcs-v2/tc-query-api/src/main/java/ru/aasmc/tracing/collector/query/QueryTransactions.java).
- **[C11]** [`02-high-level-design.md` — NFR и профиль M](02-high-level-design.md).
- **[C12]** [`JdbcAnalyticsRepository` — точные scalar/group запросы и дедупликация](../../tcs-v2/tc-persistence/src/main/java/ru/aasmc/tracing/collector/persistence/JdbcAnalyticsRepository.java).
