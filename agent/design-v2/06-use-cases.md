# 06 — TCS v2: варианты использования

**Связанные документы:** [02 Высокоуровневый проект](02-high-level-design.md) · [03 Низкоуровневый проект](03-low-level-design.md) · [04 Хранение](04-storage-design.md) · [07 Диаграммы последовательности](07-sequence-diagrams.md)

---

## 1. Участники

| Участник | Описание |
|---|---|
| **Разработчик сервиса** | Инструментирует сервис Spring Boot стартером и `@TraceAttribute(s)`. |
| **Инструментированный сервис** | Производит записи OTLP в `otlp-traces` во время выполнения. |
| **Инженер поддержки** (аналитик) | Ищет трейсы в UI по trace id, span id, user id, client id и прослеживает бизнес-операции. |
| **Оператор TCS** | Развёртывает TCS, задаёт конфигурацию (окно, определения), наблюдает метрики, обрабатывает DLQ. |
| **Часы** | Управляют обслуживанием партиций в `tc-ingester`. |

## 2. Диаграмма вариантов использования

```mermaid
flowchart LR
    dev([Service developer])
    svc([Instrumented service])
    analyst([Support engineer])
    op([TCS operator])
    clock([Clock])

    subgraph TCS v2
        UC12[UC-12 Annotate methods with TraceAttributes]
        UC01[UC-01 Ingest OTLP trace records]
        UC02[UC-02 Replay and duplicates are harmless]
        UC03[UC-03 Poison record to DLQ]
        UC04[UC-04 Retention and partition management]
        UC05[UC-05 Get trace by id]
        UC06[UC-06 Find trace by span id]
        UC07[UC-07 Search traces by attributes]
        UC08[UC-08 Discover searchable keys]
        UC09[UC-09 View a business operation]
        UC10[UC-10 Business operations of a trace]
        UC11[UC-11 Use the UI]
    end

    dev --> UC12
    svc --> UC01
    op --> UC02
    op --> UC03
    clock --> UC04
    analyst --> UC11
    UC11 --> UC05
    UC11 --> UC06
    UC11 --> UC07
    UC11 --> UC08
    UC11 --> UC09
    UC11 --> UC10
    op --> UC09
```

## 3. Общие целевые показатели

| Показатель | Значение |
|---|---|
| Актуальность | p95 ≤ 10 с от добавления в Kafka до доступности для запроса |
| Трейс по id | p95 < 500 мс (≤ 10 000 спанов) |
| Спан по id | p95 < 300 мс |
| Поиск по атрибутам | p95 < 1 с |
| Бизнес-операция | p95 < 1 с (≤ 200 трейсов) |
| Retention | 60–70 мин со значениями по умолчанию |

## 4. Сквозной пример Identity Provider

Конечный пользователь `u-42` входит в книжный магазин (`client_id = bookstore`) через IdP. Три HTTP-запроса производят три трейса:

| Трейс | Запрос | Сервисы | Установленные `@TraceAttribute` |
|---|---|---|---|
| **T1** `4bf92f3577b34da6a3ce929d0e0e4736` | `POST /login` (пароль, первый фактор) | `idp-gateway` → `idp-auth-service` → `idp-user-store` | `user_id=u-42`, `client_id=bookstore`, `auth.factor=PASSWORD`, `idp.auth_session_id=as-777` |
| **T2** `0af7651916cd43dd8448eb211c80319c` | `POST /login/otp` (второй фактор, SMS) | `idp-gateway` → `idp-auth-service` → `idp-sms-sender` | `user_id=u-42`, `auth.factor=SMS`, `idp.auth_session_id=as-777`, `oauth.authorization_code=c0de…` (SHA-256 кода) |
| **T3** `b7ad6b7169203331b7ad6b7169203331` | `POST /oauth/token` (обмен кода бэкендом книжного магазина) | `idp-gateway` → `idp-token-service` | `client_id=bookstore`, `user_id=u-42`, `oauth.authorization_code=c0de…` |

T1 и T3 напрямую не имеют общего значения; T2 связывает их. Конфигурация в `tc-query-api`:

```yaml
tcs:
  business-operations:
    definitions:
      - name: idp.login
        description: One end-user login at the IdP — password, second factor, code-to-token exchange
        keys: [idp.auth_session_id, oauth.authorization_code]
```

---

## 5. Спецификации вариантов использования

### UC-01 — Приём записей трейсов OTLP

| Поле | Значение |
|---|---|
| **Основной участник** | Инструментированный сервис (через стартер) |
| **Триггер** | `BatchSpanProcessor` экспортирует пакет (каждые 5 с или 512 спанов). |
| **Предусловия** | Топик `otlp-traces` существует; партиции существуют для текущего времени (UC-04). |
| **Последовательность** | [SD-01](07-sequence-diagrams.md#sd-01--uc-01-приём-одного-пакета-poll), [SD-00](07-sequence-diagrams.md#sd-00--uc-12-путь-производителя-внутри-сервиса) |

**Основной успешный сценарий**

1. `idp-auth-service` завершает server-спан T2. Экспортёр группирует пакет по trace id и отправляет одну запись для T2: ключ `0af7651916cd43dd8448eb211c80319c`, значение = `ExportTraceServiceRequest` с одним `ResourceSpans` (`service.name = idp-auth-service`) и 6 спанами, заголовки `tcs-searchable-attribute: user_id`, `…: auth.factor`, `…: idp.auth_session_id`, `…: oauth.authorization_code`.
2. Потребитель `tc-ingester` получает через poll пакет из 500 записей, включая эту (временная метка записи 09:15:31.600Z).
3. Он проверяет временную метку: не истекла (граница истечения 08:10), не в будущем.
4. Декодирует значение и валидирует идентификаторы и время.
5. Строит строки: 1 resource (хеш `0x5c1e…`), 6 спанов и строки атрибутов только для четырёх объявленных ключей: на спане, который их содержит, `user_id=u-42`, `auth.factor=SMS`, `idp.auth_session_id=as-777`, `oauth.authorization_code=c0de…`.
6. В одной транзакции выполняет upsert resource (пропущен: свеж в кэше), вставляет спаны и строки атрибутов с `ON CONFLICT DO NOTHING` и фиксирует.
7. Контейнер фиксирует смещения пакета.
8. T2 доступен для запросов (UC-05, UC-07) — обычно через 1–6 с после завершения спана (задержка экспорта + poll).

**Альтернативные и исключительные потоки**

- **1a. Запись не содержит searchable-ключей.** Заголовков нет; только строки `span` и `resource`.
- **1b. Сервис не использует стартер** (например, OTel Collector пишет в топик). Заголовков нет; индексируются только ключи в `tcs.indexing.additional-keys`.
- **3a. Запись старше окна** → альтернатива 2a UC-04.
- **3b. Временная метка записи более чем на `future-timestamp-tolerance` впереди** (CreateTime со сломанными часами производителя) → DLQ с `FUTURE_TIMESTAMP` (UC-03).
- **4a. Недекодируемая или недопустимая** → UC-03.
- **6a. PostgreSQL недоступен.** Транзакция завершается сбоем; обработчик ошибок повторяет пакет с задержкой до 30 с; ничего не фиксируется; Kafka буферизует. Когда PostgreSQL возвращается, приём догоняет с максимальной скоростью.
- **6b. Нет партиции для строки (`23514`).** Слушатель обеспечивает партиции, и пакет повторяется (UC-04).
- **Частичные трейсы.** Спаны `idp-sms-sender` T2 поступают в другой записи, возможно, в другом пакете poll или секундами позже. Они записываются независимо; трейс собирается при чтении.

**Постусловия**

- Каждый спан пакета хранится ровно один раз; searchable-значения индексируются; смещения фиксируются после фиксации базы данных.

**Бизнес-правила**

- BR-01-1: Индексируются только объявленные ключи (02 ADR-05). Остальные атрибуты хранятся, но по ним нельзя искать.
- BR-01-2: Временем партиции является временная метка записи, а не время спана (02 ADR-03).
- BR-01-3: Несоответствие ключа полезной нагрузке учитывается, а не отклоняется.

---

### UC-02 — Повторное воспроизведение и дубликаты безвредны

| Поле | Значение |
|---|---|
| **Основной участник** | Оператор TCS (намеренное повторное воспроизведение) или система (авария между фиксацией базы данных и фиксацией смещения) |
| **Триггер** | `kafka-consumer-groups --reset-offsets --to-datetime …` для группы `tc-ingester` или rebalance после аварии. |
| **Последовательность** | [SD-02](07-sequence-diagrams.md#sd-02--uc-02-повторное-воспроизведение-после-аварии-между-фиксацией-базы-данных-и-фиксацией-смещения) |

**Основной успешный сценарий**

1. Pod инжестора фиксирует транзакцию и завершается до фиксации смещений.
2. Другой потребитель получает те же записи (те же партиции, смещения, временные метки).
3. Он строит идентичные строки; `received_at` равен временной метке Kafka, поэтому `span_uk` и `trace_attribute_uk` конфликтуют; ничего не вставляется.
4. Смещения фиксируются.

**Альтернативы**

- **Повторное воспроизведение последнего часа оператором** (например, после восстановления PostgreSQL, 04 §13). Записи, всё ещё находящиеся в окне, записываются (или пропускаются как дубликаты); более старые учитываются как истёкшие.

**Постусловия**: набор строк такой же, как без повторного воспроизведения.

---

### UC-03 — Poison-запись в DLQ

| Поле | Значение |
|---|---|
| **Основной участник** | Система |
| **Триггер** | Запись невозможно декодировать или она не проходит валидацию. |
| **Последовательность** | [SD-03](07-sequence-diagrams.md#sd-03--uc-03-poison-запись-в-dlq) |

**Основной успешный сценарий**

1. Значение записи — JSON `TraceMessage` v1 (сервис всё ещё на старом стартере).
2. `ExportTraceServiceRequest.parseFrom` выбрасывает `InvalidProtocolBufferException`.
3. Инжестор публикует исходные ключ и значение в `otlp-traces.dlq` с заголовками `tcs-dlq-reason=UNDECODABLE`, `tcs-dlq-exception=<message>`, `tcs-dlq-source-partition`, `tcs-dlq-source-offset` и ждёт подтверждения.
4. Остальная часть пакета записывается нормально; смещения фиксируются.
5. `tcs.ingest.records{outcome=dead_letter}` увеличивается; оператор получает оповещение.

**Альтернативы**

- **2a. Недопустимая длина id или полностью нулевой id** → `INVALID_ID`. **2b. `end < start`** → `INVALID_TIME`. **2c. Временная метка слишком далеко впереди** → `FUTURE_TIMESTAMP`.
- **3a. DLQ недоступен.** Отправка истекает по времени; пакет завершается сбоем и повторяется (запись не теряется; poison-запись может быть опубликована дважды).
- **Повторная обработка.** После исправления производителя или TCS оператор повторно воспроизводит записи DLQ в `otlp-traces` стандартным инструментом (например, `kcat`); в v2 у TCS нет эндпоинта повторной обработки.

**Бизнес-правила**: BR-03-1: один недопустимый спан отклоняет всю запись.

---

### UC-04 — Retention и управление партициями

| Поле | Значение |
|---|---|
| **Основной участник** | Часы (`PartitionMaintainer`, каждую минуту, один экземпляр через advisory lock) |
| **Предусловия** | Конфигурация `tcs.retention.*` (по умолчанию: окно 1 ч, ширина 10 мин, ahead 30 мин, grace 1 мин, lock timeout 2 с). |
| **Последовательность** | [SD-04](07-sequence-diagrams.md#sd-04--uc-04-обслуживание-партиций) |

**Основной успешный сценарий** (now = 10:47:00Z)

1. Каждый из следующих шагов выполняется в собственной транзакции, которая сначала берёт `pg_try_advisory_xact_lock`; экземпляр, не получивший блокировку, пропускает шаг.
2. `tc.ensure_partitions(09:40, 11:17, 10 min)` создаёт партиции до `[11:10, 11:20)` для `span` и `trace_attribute` (те, которые ещё не существуют).
3. `tc.drop_partitions_ending_before(09:40, 2 s)` удаляет `span_p20261128t093000` и `trace_attribute_p20261128t093000` и сразу фиксирует, освобождая родителей.
4. Только после успешного drop: `tc.delete_resources_last_seen_before(09:30)` удаляет resource сервисов, прекративших отправку, и
5. `tc.analyze_data_tables()` обновляет статистику планировщика родителей и партиций (та же транзакция, что шаг 4).
6. `tcs.partitions.ahead` сообщает 30 мин.

**Альтернативы**

- **2a. Поступают истёкшие записи** (сбой инжестора дольше окна, затем догон). Записи с временной меткой < 09:40 учитываются в `tcs.ingest.records{outcome=expired}` и пропускаются; их смещения фиксируются.
- **3a. Drop не может получить блокировку в течение 2 с** (длительный запрос на родителе). Функция завершается сбоем; транзакция откатывается; следующий запуск повторяет. Оповещение срабатывает после 3 последовательных сбоев.
- **Первый запуск на пустой схеме.** Migrator создал первые партиции; maintainer также выполняется до запуска слушателя.
- **Ширина изменена с 10 на 5 мин.** Новые партиции продолжаются от новейшей верхней границы с шириной 5 мин; старые удаляются по расписанию.
- **Окно изменено с 1 ч на 2 ч.** Вступает в силу при следующем запуске: ничего не удаляется, пока данным не исполнится 2 ч. Использование диска удваивается (04 §9.3).

**Постусловия**: партиции существуют от границы истечения до `now + ahead`; ничего старше `now − window − grace − width` не остаётся.

---

### UC-05 — Получение трейса по id

| Поле | Значение |
|---|---|
| **Основной участник** | Инженер поддержки (UI) |
| **Триггер** | Trace id из строки лога, отчёта об ошибке или результата поиска. |
| **Последовательность** | [SD-05](07-sequence-diagrams.md#sd-05--uc-05-получение-трейса-по-id) |

**Основной успешный сценарий**

```http
GET /api/v2/traces/0af7651916cd43dd8448eb211c80319c
Authorization: Bearer eyJ…
```

```json
HTTP/1.1 200 OK
{
  "traceId": "0af7651916cd43dd8448eb211c80319c",
  "summary": {
    "traceId": "0af7651916cd43dd8448eb211c80319c",
    "rootServiceName": "idp-gateway", "rootSpanName": "POST /login/otp", "rootSpanFound": true,
    "start": "2026-11-28T09:15:30.912Z", "duration": "PT0.684S",
    "spanCount": 14, "errorCount": 0,
    "serviceNames": ["idp-auth-service", "idp-gateway", "idp-sms-sender"]
  },
  "spans": [
    {
      "spanId": "b9c7c989f97918e1", "parentSpanId": null, "name": "POST /login/otp", "kind": "SERVER",
      "serviceName": "idp-gateway", "start": "2026-11-28T09:15:30.912Z", "durationNanos": 684000000,
      "statusCode": "UNSET", "statusMessage": null,
      "attributes": [
        { "key": "http.request.method", "type": "string", "value": "POST" },
        { "key": "http.response.status_code", "type": "int", "value": "200" }
      ],
      "events": [], "links": [], "resource": "5c1e9a0b7d3f2e11",
      "scope": { "name": "io.micrometer.tracing", "version": null },
      "receivedAt": "2026-11-28T09:15:36.003Z"
    },
    {
      "spanId": "00f067aa0ba902b7", "parentSpanId": "b9c7c989f97918e1", "name": "SecondFactorService.verify",
      "kind": "INTERNAL", "serviceName": "idp-auth-service", "start": "2026-11-28T09:15:30.950Z",
      "durationNanos": 590000000, "statusCode": "UNSET", "statusMessage": null,
      "attributes": [
        { "key": "user_id", "type": "string", "value": "u-42" },
        { "key": "auth.factor", "type": "string", "value": "SMS" },
        { "key": "idp.auth_session_id", "type": "string", "value": "as-777" },
        { "key": "oauth.authorization_code", "type": "string", "value": "c0de5e1f…" }
      ],
      "events": [], "links": [], "resource": "7aa01d44c2b9e803",
      "scope": { "name": "io.micrometer.tracing", "version": null },
      "receivedAt": "2026-11-28T09:15:31.600Z"
    }
  ],
  "resources": {
    "5c1e9a0b7d3f2e11": { "schemaUrl": null, "attributes": [ { "key": "service.name", "type": "string", "value": "idp-gateway" } ] },
    "7aa01d44c2b9e803": { "schemaUrl": null, "attributes": [ { "key": "service.name", "type": "string", "value": "idp-auth-service" } ] }
  },
  "truncated": false
}
```

(Ещё 12 спанов опущены.)

**Альтернативы**

- **Не найдено** → `404 TRACE_NOT_FOUND`, detail "not found within the retention window of 1 h".
- **Недопустимый id** (`0af7…` из 31 символа) → `400 INVALID_TRACE_ID`.
- **Корневой фрагмент истёк или ещё не поступил** → `rootSpanFound = false`; UI показывает «partial trace».
- **Более 10 000 спанов** → первые 10 000 по времени начала, `truncated = true`.

---

### UC-06 — Поиск трейса по span id

| Поле | Значение |
|---|---|
| **Основной участник** | Инженер поддержки |
| **Триггер** | Span id из строки лога (`spanId` в MDC) или другого инструмента. |
| **Последовательность** | [SD-06](07-sequence-diagrams.md#sd-06--uc-06-поиск-трейса-по-span-id) |

**Основной успешный сценарий**

```http
GET /api/v2/spans/00f067aa0ba902b7
```

```json
{
  "spanId": "00f067aa0ba902b7",
  "matches": [
    { "traceId": "0af7651916cd43dd8448eb211c80319c", "spanName": "SecondFactorService.verify",
      "serviceName": "idp-auth-service", "start": "2026-11-28T09:15:30.950Z" }
  ]
}
```

UI переходит на `/traces/0af7651916cd43dd8448eb211c80319c?span=00f067aa0ba902b7` и выделяет спан.

**Альтернативы**: совпадений нет → пустой список, UI сообщает «not found within 1 h»; несколько совпадений → UI перечисляет их.

---

### UC-07 — Поиск трейсов по атрибутам

| Поле | Значение |
|---|---|
| **Основной участник** | Инженер поддержки |
| **Триггер** | «Пользователь u-42 сообщает, что вход в книжный магазин не удался около 09:15». |
| **Последовательность** | [SD-07](07-sequence-diagrams.md#sd-07--uc-07-поиск-трейсов-по-атрибутам) |

**Основной успешный сценарий**

```http
GET /api/v2/traces?attr.user_id=u-42&attr.client_id=bookstore&from=2026-11-28T09:00:00Z&limit=20
```

1. API разбирает два критерия и временной диапазон.
2. Находит трейсы, имеющие как `user_id=u-42`, так и `client_id=bookstore` (T1 и T3; у T2 нет `client_id`).
3. Загружает сводки страницы.

```json
{
  "traces": [
    { "traceId": "b7ad6b7169203331b7ad6b7169203331", "rootServiceName": "idp-gateway",
      "rootSpanName": "POST /oauth/token", "rootSpanFound": true, "start": "2026-11-28T09:15:40.020Z",
      "duration": "PT0.121S", "spanCount": 7, "errorCount": 0, "serviceNames": ["idp-gateway", "idp-token-service"] },
    { "traceId": "4bf92f3577b34da6a3ce929d0e0e4736", "rootServiceName": "idp-gateway",
      "rootSpanName": "POST /login", "rootSpanFound": true, "start": "2026-11-28T09:15:02.130Z",
      "duration": "PT0.412S", "spanCount": 11, "errorCount": 0,
      "serviceNames": ["idp-auth-service", "idp-gateway", "idp-user-store"] }
  ],
  "nextCursor": null
}
```

4. Инженер открывает T1 и оттуда операцию `idp.login` (UC-10), которая привлекает T2.

**Альтернативы**

- **Нет критерия** → `400 NO_CRITERIA` (поиск trace id и span id имеет собственные эндпоинты).
- **`from` раньше окна** → ограничивается; заголовок ответа `Warning: 299 - "from clamped to the retention window start 2026-11-28T08:10:00Z"`.
- **Ключ не searchable** (например, `attr.http.route=/login`): строк не существует, поэтому результат пуст. Селектор ключей UI предлагает только ключи, встреченные в окне (UC-08), что на практике предотвращает это.
- **Слишком широкий** (`attr.auth.factor=SMS` за час) → может достичь тайм-аута 5 с → `503 QUERY_TIMEOUT` «add another criterion or narrow the time range».
- **Следующая страница** → `cursor=<nextCursor>`.

**Бизнес-правила**: BR-07-1: критерии объединяются AND; BR-07-2: значения точно совпадают как канонический текст (04 §5.3); BR-07-3 (изменено, ревью фазы 3): результаты упорядочены по trace id по убыванию — стабильный порядок, потому что агрегаты совпадающих спанов изменяются при поздно поступающих спанах и перемещали трейсы через cursor страниц.

---

### UC-08 — Обнаружение searchable-ключей

| Поле | Значение |
|---|---|
| **Основной участник** | Инженер поддержки (автодополнение UI); разработчик сервиса (проверка работы нового ключа) |
| **Последовательность** | [SD-08](07-sequence-diagrams.md#sd-08--uc-08-обнаружение-searchable-ключей) |

**Основной успешный сценарий**

```http
GET /api/v2/attribute-keys
```

```json
["auth.factor", "client_id", "idp.auth_session_id", "oauth.authorization_code", "user_id"]
```

**Как ключ становится searchable** (для разработчика):

1. Аннотировать метод: `@TraceAttribute(key = "order_id", value = "id")` (UC-12). `searchable` по умолчанию равен `true`.
2. Развернуть. Первый спан с `order_id` экспортируется с заголовком `tcs-searchable-attribute: order_id`.
3. В течение нескольких секунд `order_id` появляется в `/attribute-keys`. Изменение TCS не требуется.

Альтернативы: ключи, заданные без аннотации, делаются searchable с `tcs.tracing.searchable-attribute-keys` (стартер) или `tcs.indexing.additional-keys` (TCS); поля baggage tag автоматически являются searchable.

---

### UC-09 — Просмотр бизнес-операции

| Поле | Значение |
|---|---|
| **Основной участник** | Инженер поддержки |
| **Триггер** | «Показать весь вход сессии `as-777`». |
| **Предусловия** | Определение `idp.login` настроено; T1, T2, T3 находятся в окне. |
| **Последовательность** | [SD-09](07-sequence-diagrams.md#sd-09--uc-09-обход-входа-idp-t1-t2-t3) |

**Основной успешный сценарий**

```http
GET /api/v2/business-operations/idp.login?key=idp.auth_session_id&value=as-777
```

1. API проверяет, что `idp.login` существует и `idp.auth_session_id` является одним из его ключей.
2. **Раунд 1.** Трейсы с `idp.auth_session_id=as-777` → {T1, T2}. Значения ключей определения на T1, T2 → `as-777` (известно), `oauth.authorization_code=c0de…` (новое).
3. **Раунд 2.** Трейсы с `oauth.authorization_code=c0de…` → {T2, T3}; T3 новый. Значения на T3 → `c0de…` (известно): новых значений нет, обход заканчивается.
4. Сводки T1, T2, T3 загружаются и упорядочиваются по началу.

```json
{
  "definition": "idp.login",
  "primaryValues": ["as-777"],
  "start": "2026-11-28T09:15:02.130Z",
  "end": "2026-11-28T09:15:40.141Z",
  "hasErrors": false,
  "truncated": false,
  "traces": [
    { "summary": { "traceId": "4bf92f3577b34da6a3ce929d0e0e4736", "rootSpanName": "POST /login", "…": "…" },
      "linkingValues": [ { "key": "idp.auth_session_id", "value": "as-777", "spanId": "a3ce929d0e0e4736" } ] },
    { "summary": { "traceId": "0af7651916cd43dd8448eb211c80319c", "rootSpanName": "POST /login/otp", "…": "…" },
      "linkingValues": [ { "key": "idp.auth_session_id", "value": "as-777", "spanId": "00f067aa0ba902b7" },
                         { "key": "oauth.authorization_code", "value": "c0de5e1f…", "spanId": "00f067aa0ba902b7" } ] },
    { "summary": { "traceId": "b7ad6b7169203331b7ad6b7169203331", "rootSpanName": "POST /oauth/token", "…": "…" },
      "linkingValues": [ { "key": "oauth.authorization_code", "value": "c0de5e1f…", "spanId": "e457b5a2e4d86bd1" } ] }
  ]
}
```

UI показывает три трейса на одной оси времени (первый фактор → второй фактор → обмен токена) с диапазоном 38 с.

**Альтернативы**

- **Начало с alias**: `?key=oauth.authorization_code&value=c0de…` находит {T2, T3}, затем `as-777` → T1. Тот же результат.
- **T3 поступил до T2** (или фрагмент T2 с кодом ещё в пути): начало с `as-777` возвращает только {T1, T2}, пока этот фрагмент не сохранён; следующий запрос включает T3. Шаг слияния не нужен, потому что ничего не сохраняется.
- **T1 истёк** (вход занял больше окна или просматривается позже): результат содержит T2, T3; `primaryValues` по-прежнему содержит `as-777` (из T2).
- **Значение hub**: ошибочно настроенный ключ, такой как `client_id`, связал бы тысячи трейсов. Обход останавливается после `max-traces` (200): `truncated = true`, баннер UI «operation truncated — check the definition's keys».
- **Неизвестное определение** → `404 UNKNOWN_DEFINITION`. **Чужой ключ** → `400 KEY_NOT_IN_DEFINITION`.
- **Ни один трейс не имеет значения** → `200` с пустыми `traces`.

**Бизнес-правила**

- BR-09-1: Связывание вычисляется во время запроса из индекса атрибутов (02 ADR-06).
- BR-09-2: Следуют только ключи определения; определения никогда не смешиваются.
- BR-09-3: Операция содержит ошибки, если любой из её трейсов имеет спан с ошибкой.

---

### UC-10 — Бизнес-операции трейса

| Поле | Значение |
|---|---|
| **Основной участник** | Инженер поддержки (представление трейса) |
| **Последовательность** | [SD-10](07-sequence-diagrams.md#sd-10--uc-10-бизнес-операции-трейса) |

**Основной успешный сценарий**

```http
GET /api/v2/traces/b7ad6b7169203331b7ad6b7169203331/business-operations
```

1. Для каждого настроенного определения обход начинается с T3.
2. `idp.login`: значения T3 → `c0de…` → {T2, T3} → `as-777` → {T1} → ничего нового. Результат: T1, T2, T3.
3. Определения, для которых T3 не имеет значения, опускаются.

Ответ: список с одним `BusinessOperationView`, как в UC-09. Представление трейса показывает chip «idp.login · as-777 · 3 traces», ведущий на страницу операции.

---

### UC-11 — Использование UI

| Поле | Значение |
|---|---|
| **Основной участник** | Инженер поддержки |
| **Последовательность** | [SD-11](07-sequence-diagrams.md#sd-11--uc-11-вход-в-ui-и-поиск) |

**Основной успешный сценарий**

1. Инженер открывает `https://tcs.example.org`; `oidc-client-ts` перенаправляет на корпоративный IdP (Authorization Code + PKCE) и возвращает с токенами.
2. На странице поиска он вставляет 32-символьный id → представление трейса (UC-05); 16-символьный id → поиск спана (UC-06); или добавляет строки атрибутов с автодополнением ключа (UC-08) → результаты (UC-07).
3. В представлении трейса он раскрывает спаны в waterfall, открывает сведения о спане (атрибуты, события, связи, resource) и переходит по chip бизнес-операции (UC-10) на временную шкалу операции (UC-09).

**Альтернативы**: токен истёк → незаметное обновление, иначе повторный вход; `403` (отсутствует `tcs.read`) → страница «no access»; `503 QUERY_TIMEOUT` → встроенное сообщение с подсказкой.

---

### UC-12 — Аннотирование методов `@TraceAttributes`

| Поле | Значение |
|---|---|
| **Основной участник** | Разработчик сервиса |
| **Предусловия** | Сервис зависит от `otlp-kafka-export-tracing-starter` 0.1.x. |
| **Последовательность** | [SD-00](07-sequence-diagrams.md#sd-00--uc-12-путь-производителя-внутри-сервиса) |

**Основной успешный сценарий**

```java
@Service
class SecondFactorService {

    @TraceAttributes({
            @TraceAttribute(key = "user_id", value = "userId"),
            @TraceAttribute(key = "auth.factor", value = "factor"),                 // enum → "SMS"
            @TraceAttribute(key = "idp.auth_session_id", value = "#sessionId"),     // argument by name
            @TraceAttribute(key = "oauth.authorization_code",
                            value = "T(ru.example.idp.Hashes).sha256(authorizationCode)"),
            @TraceAttribute(key = "otp.attempt", value = "#attempt", searchable = false)   // stored, not indexed
    })
    SecondFactorResult verify(String sessionId, String otp, int attempt) { … }
}
```

1. `verify` возвращает `SecondFactorResult(userId="u-42", factor=SMS, authorizationCode="…")`.
2. Перехватчик вычисляет пять выражений по результату (root) и аргументам и устанавливает `user_id`, `auth.factor`, `idp.auth_session_id`, `oauth.authorization_code` как строки и `otp.attempt` как int на `Span.current()`.
3. Добавляет четыре searchable-ключа в `SearchableAttributeKeys`.
4. При экспорте спана его запись содержит четыре заголовка `tcs-searchable-attribute`.

**Альтернативы**

- **Повторяющаяся форма**: пять аннотаций `@TraceAttribute` непосредственно на методе — идентичное поведение.
- **Метод выбрасывает исключение**: атрибуты не устанавливаются; исключение распространяется без изменений.
- **Метод возвращает `null`**: применяются выражения, использующие только аргументы (`#sessionId`); читающие результат пропускаются (лог DEBUG).
- **Ошибка выражения** (опечатка `userid`): лог WARN с ключом, выражением и методом; остальные атрибуты всё равно устанавливаются; результат метода возвращается.
- **Существующие одиночные использования `@TraceAttribute(key, value)`** продолжают работать без изменений.

---

## 6. Трассируемость

### 6.1 Требования к вариантам использования, компонентам и таблицам

| FR | Варианты использования | Компоненты | Таблицы |
|---|---|---|---|
| FR-01, FR-02 | UC-01 | `OtlpRecordListener`, `IngestService`, `SpanBatchWriter` | `span`, `resource`, `trace_attribute` |
| FR-03 | UC-02 | `SpanBatchWriter` | Уникальные ключи с `received_at` |
| FR-04 | UC-03 | `OtlpRecordDecoder`, `DeadLetterPublisher` | — |
| FR-05 | UC-04 | `PartitionMaintainer`, `RetentionWindow` | `data_partition`, функции партиций |
| FR-06 | UC-05 | `TraceAssembler`, `TraceReader` | `span`, `resource` |
| FR-07 | UC-06 | `TraceReader` | `span` (`span_span_id_idx`) |
| FR-08, FR-09 | UC-07, UC-08, UC-01 | `AttributeSearch`, `SearchableKeySelector` | `trace_attribute` |
| FR-10 | UC-09, UC-10 | `OperationLinker`, `TraceAttributeLinks` | `trace_attribute` |
| FR-11 | UC-08, UC-09 | `SearchController`, `BusinessOperationController` | `trace_attribute` |
| FR-12 | UC-11 | `tc-ui` | — |
| FR-13, FR-14 | UC-12 | Стартер: `KafkaSpanExporter`, `TraceAttributeInterceptor` | — |

### 6.2 Варианты использования к диаграммам последовательности

| UC | SD |
|---|---|
| UC-01 | SD-00, SD-01 |
| UC-02 | SD-02 |
| UC-03 | SD-03 |
| UC-04 | SD-04 |
| UC-05 | SD-05 |
| UC-06 | SD-06 |
| UC-07 | SD-07 |
| UC-08 | SD-08 |
| UC-09 | SD-09 |
| UC-10 | SD-10 |
| UC-11 | SD-11 |
| UC-12 | SD-00 |
