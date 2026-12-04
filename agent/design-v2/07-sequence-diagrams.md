# 07 — TCS v2: диаграммы последовательности

**Связанные документы:** [03 Низкоуровневый проект](03-low-level-design.md) · [04 Хранение](04-storage-design.md) · [06 Варианты использования](06-use-cases.md)

| SD | Вариант использования | Тема |
|---|---|---|
| SD-00 | UC-12, UC-01 | Путь производителя внутри сервиса |
| SD-01 | UC-01 | Приём одного пакета poll |
| SD-02 | UC-02 | Повторное воспроизведение после аварии |
| SD-03 | UC-03 | Poison-запись в DLQ |
| SD-04 | UC-04 | Обслуживание партиций |
| SD-05 | UC-05 | Получение трейса по id |
| SD-06 | UC-06 | Поиск трейса по span id |
| SD-07 | UC-07 | Поиск трейсов по атрибутам |
| SD-08 | UC-08 | Обнаружение searchable-ключей |
| SD-09 | UC-09 | Обход входа IdP T1, T2, T3 |
| SD-10 | UC-10 | Бизнес-операции трейса |
| SD-11 | UC-11 | Вход в UI и поиск |

---

## SD-00 — UC-12 Путь производителя внутри сервиса

```mermaid
sequenceDiagram
    autonumber
    participant C as Caller (HTTP server span current)
    participant P as Spring AOP proxy
    participant A as TraceAttributeInterceptor
    participant S as SecondFactorService.verify
    participant SP as Span.current()
    participant K as SearchableAttributeKeys
    participant B as BatchSpanProcessor (Spring Boot's)
    participant E as KafkaSpanExporter
    participant M as TraceRequestMarshaler
    participant T as KafkaTemplate (owned by the exporter)
    participant KF as Kafka otlp-traces

    C->>P: verify("as-777", otp, 1)
    P->>A: around advice
    A->>S: proceed()
    S-->>A: SecondFactorResult(u-42, SMS, code)
    A->>A: attributes(method, targetClass) — cached merged @TraceAttribute list
    loop each @TraceAttribute
        A->>A: evaluate SpEL (root = result, #sessionId, #p0, #result, #args)
        A->>SP: setAttribute(key, typed value)
        opt searchable = true
            A->>K: add(key)
        end
    end
    A-->>C: result
    Note over C,SP: the server span ends later
    SP->>B: onEnd(span)
    B->>E: export(batch) after 5 s or 512 spans
    E->>E: group spans by trace id
    loop each trace in the batch
        E->>M: create(spans of the trace)
        M-->>E: ExportTraceServiceRequest bytes
        E->>K: contains(key) for each span attribute key
        E->>T: send(ProducerRecord key = trace id, value = bytes, headers tcs-searchable-attribute*)
    end
    T->>KF: produce (idempotent, acks=all, zstd)
    KF-->>T: ack
    T-->>E: future completed
    E-->>B: CompletableResultCode.ofAll(…) succeeded
```

---

## SD-01 — UC-01 Приём одного пакета poll

```mermaid
sequenceDiagram
    autonumber
    participant KF as Kafka otlp-traces
    participant L as OtlpRecordListener
    participant I as IngestService (@Transactional)
    participant W as RetentionWindow
    participant D as OtlpRecordDecoder
    participant BB as IngestBatchBuilder
    participant RC as ResourceWriteCache
    participant SW as SpanBatchWriter
    participant PG as PostgreSQL primary

    L->>KF: poll (≤ 500 records)
    KF-->>L: records
    L->>I: ingest(records)
    I->>PG: BEGIN
    loop each record
        I->>W: isExpired(timestamp, now)? isTooFarInFuture?
        W-->>I: no
        I->>D: decode(value)
        D-->>I: Accepted(resource spans)
        I->>I: searchable keys = headers ∪ additional-keys
    end
    I->>BB: build(accepted)
    BB-->>I: IngestBatch(resources, spans, attribute rows)
    I->>SW: write(batch)
    SW->>RC: which resource hashes need a refresh?
    RC-->>SW: none (all fresh)
    SW->>PG: INSERT INTO tc.span SELECT … FROM unnest(…) ON CONFLICT DO NOTHING
    SW->>PG: INSERT INTO tc.trace_attribute SELECT … FROM unnest(…) ON CONFLICT DO NOTHING
    I->>PG: COMMIT
    PG-->>I: ok
    I-->>L: IngestResult
    L->>KF: commit offsets (AckMode.BATCH)
```

---

## SD-02 — UC-02 Повторное воспроизведение после аварии между фиксацией базы данных и фиксацией смещения

```mermaid
sequenceDiagram
    autonumber
    participant KF as Kafka
    participant A as Ingester pod A
    participant B as Ingester pod B
    participant PG as PostgreSQL

    A->>KF: poll partition 7, offsets 1000–1499
    A->>PG: BEGIN; INSERT spans, attributes; COMMIT
    PG-->>A: ok
    A--xA: pod killed before the offset commit
    KF->>B: rebalance: partition 7 assigned, committed offset 1000
    B->>KF: poll offsets 1000–1499 (same timestamps)
    B->>PG: BEGIN; INSERT … ON CONFLICT DO NOTHING
    Note over PG: span_uk (trace_id, span_id, received_at) and<br/>trace_attribute_uk conflict → 0 rows inserted
    B->>PG: COMMIT
    B->>KF: commit offset 1500
```

---

## SD-03 — UC-03 Poison-запись в DLQ

```mermaid
sequenceDiagram
    autonumber
    participant KF as Kafka otlp-traces
    participant I as IngestService
    participant D as OtlpRecordDecoder
    participant DL as DeadLetterPublisher
    participant DQ as Kafka otlp-traces.dlq
    participant PG as PostgreSQL

    KF-->>I: batch incl. record p3/o8812 (v1 TraceMessage JSON)
    I->>D: decode(value)
    D-->>I: Rejected(UNDECODABLE, "Protocol message tag had invalid wire type")
    I->>DL: publish(record, UNDECODABLE, detail)
    DL->>DQ: send original key/value + tcs-dlq-* headers
    DQ-->>DL: ack (waited, timeout 10 s)
    I->>PG: write the other records; COMMIT
    I-->>KF: offsets committed (the poison record is behind us)
    alt DLQ unavailable
        DL--xI: timeout
        I->>PG: ROLLBACK
        Note over I,KF: error handler retries the whole batch with back-off
    end
```

---

## SD-04 — UC-04 Обслуживание партиций

```mermaid
sequenceDiagram
    autonumber
    participant S as Scheduler (every 1 min, each ingester pod)
    participant PM as PartitionMaintainer
    participant W as RetentionWindow
    participant PG as PostgreSQL primary

    S->>PM: maintain() at 10:47
    Note over PM,PG: each step is its own transaction that first takes pg_try_advisory_xact_lock(…); if another pod holds it, the step is skipped
    PM->>W: expiryBoundary(now)=09:40, coverUntil(now)=11:17, dropBoundary(now)=09:40
    PM->>PG: BEGIN; lock; SELECT tc.ensure_partitions('09:40', '11:17', '10 min'); COMMIT
    PG-->>PM: 2 created ([11:10, 11:20) for span and trace_attribute, CREATE + ATTACH)
    PM->>PG: BEGIN; lock; SELECT tc.drop_partitions_ending_before('09:40', '2 s')
    alt lock on parents within 2 s
        PG-->>PM: 2 dropped ([09:30, 09:40))
        PM->>PG: COMMIT (releases ACCESS EXCLUSIVE on the parents)
        PM->>PG: BEGIN; lock; SELECT tc.delete_resources_last_seen_before('09:30'); SELECT tc.analyze_data_tables(); COMMIT
    else lock timeout
        PG-->>PM: ERROR 55P03 lock_not_available
        PM->>PG: ROLLBACK
        Note over PM: metric + retry next minute; resources are kept
    end
```

---

## SD-05 — UC-05 Получение трейса по id

```mermaid
sequenceDiagram
    autonumber
    participant UI as tc-ui
    participant TC as TraceController
    participant TA as TraceAssembler
    participant TR as TraceReader
    participant R as PostgreSQL replica

    UI->>TC: GET /api/v2/traces/0af7…319c (Bearer JWT)
    TC->>TC: TraceId.parse
    TC->>TA: assemble(traceId)
    TA->>TR: spans(traceId, 10 001)
    TR->>R: SET LOCAL statement_timeout = '5s'; SELECT … FROM tc.span WHERE trace_id = $1 ORDER BY start_time, span_id LIMIT 10001
    R-->>TR: 14 rows (Append of ≤ 8 index scans)
    TR->>R: SELECT … FROM tc.resource WHERE resource_hash = ANY($1)
    R-->>TR: 3 rows
    TA->>TA: TraceSummary.of(spans); map JSON to AttributeViews
    TA-->>TC: TraceView
    TC-->>UI: 200 TraceView
    alt no rows
        TC-->>UI: 404 TRACE_NOT_FOUND
    end
```

---

## SD-06 — UC-06 Поиск трейса по span id

```mermaid
sequenceDiagram
    autonumber
    participant UI as tc-ui
    participant TC as TraceController
    participant TR as TraceReader
    participant R as replica

    UI->>TC: GET /api/v2/spans/00f067aa0ba902b7
    TC->>TR: tracesContainingSpan(spanId, 10)
    TR->>R: SELECT trace_id, name, service_name, start_time FROM tc.span WHERE span_id = $1 ORDER BY start_time DESC LIMIT 10
    R-->>TR: 1 row
    TC-->>UI: SpanMatches (1)
    UI->>UI: navigate /traces/0af7…319c?span=00f067aa0ba902b7
    UI->>TC: GET /api/v2/traces/0af7…319c (SD-05)
```

---

## SD-07 — UC-07 Поиск трейсов по атрибутам

```mermaid
sequenceDiagram
    autonumber
    participant UI as tc-ui
    participant SC as SearchController
    participant AS as AttributeSearch
    participant SR as AttributeSearchRepository
    participant TS as TraceSummaries
    participant R as replica

    UI->>SC: GET /api/v2/traces?attr.user_id=u-42&attr.client_id=bookstore&from=09:00Z&limit=20
    SC->>AS: search(criteria [user_id=u-42, client_id=bookstore], from, to=now, 20, cursor=null)
    AS->>AS: clamp from to the window; received_from = from − 1 min
    AS->>SR: matchingTraces(criteria, range, 21, cursor)
    SR->>R: WITH criteria … GROUP BY trace_id HAVING count(DISTINCT (key, value)) = 2 ORDER BY trace_id DESC LIMIT 21
    R-->>SR: [T3, T1]
    AS->>TS: summaries([T3, T1])
    TS->>R: SELECT trace_id, count(*), … FROM tc.span WHERE trace_id = ANY($1) GROUP BY trace_id
    R-->>TS: 2 rows
    AS-->>SC: TraceSearchPage(traces, nextCursor = null)
    SC-->>UI: 200
```

---

## SD-08 — UC-08 Обнаружение searchable-ключей

```mermaid
sequenceDiagram
    autonumber
    participant Dev as Developer
    participant Svc as Service with starter
    participant KF as Kafka
    participant Ing as tc-ingester
    participant PG as PostgreSQL
    participant UI as tc-ui
    participant Q as tc-query-api

    Dev->>Svc: deploy with @TraceAttribute(key = "order_id", …)
    Svc->>KF: record with header tcs-searchable-attribute: order_id
    KF->>Ing: poll
    Ing->>PG: INSERT trace_attribute (key = 'order_id', …)
    UI->>Q: GET /api/v2/attribute-keys
    Q->>Q: cache miss (TTL 30 s)
    Q->>PG: WITH RECURSIVE seen(key) … skip scan
    PG-->>Q: [auth.factor, client_id, …, order_id, user_id]
    Q-->>UI: keys
```

---

## SD-09 — UC-09 Обход входа IdP T1, T2, T3

```mermaid
sequenceDiagram
    autonumber
    participant UI as tc-ui
    participant BC as BusinessOperationController
    participant OL as OperationLinker (domain)
    participant CL as TraceAttributeLinks (CorrelationLookup)
    participant TS as TraceSummaries
    participant R as replica

    UI->>BC: GET /api/v2/business-operations/idp.login?key=idp.auth_session_id&value=as-777
    BC->>BC: definition idp.login exists, key belongs to it
    BC->>OL: link(idp.login, FromValue(idp.auth_session_id=as-777))
    Note over OL: round 1
    OL->>CL: tracesWith([as-777], 201)
    CL->>R: SELECT DISTINCT trace_id … JOIN unnest(keys, values)
    R-->>CL: {T1, T2}
    OL->>CL: valuesOf({T1, T2}, [idp.auth_session_id, oauth.authorization_code])
    CL->>R: SELECT trace_id, span_id, key, value, start_time … WHERE trace_id = ANY AND key = ANY
    R-->>CL: (T1, as-777), (T2, as-777), (T2, code=c0de…)
    Note over OL: new value: code=c0de… — round 2
    OL->>CL: tracesWith([code=c0de…], 201)
    R-->>CL: {T2, T3}
    OL->>CL: valuesOf({T3}, keys)
    R-->>CL: (T3, code=c0de…)
    Note over OL: no new values — done (3 traces, not truncated)
    OL-->>BC: BusinessOperation
    BC->>TS: summaries({T1, T2, T3})
    TS->>R: grouped span query
    BC-->>UI: 200 BusinessOperationView (ordered T1, T2, T3)
```

---

## SD-10 — UC-10 Бизнес-операции трейса

```mermaid
sequenceDiagram
    autonumber
    participant UI as tc-ui (trace view of T3)
    participant BC as BusinessOperationController
    participant OL as OperationLinker
    participant CL as CorrelationLookup
    participant TS as TraceSummaries

    UI->>BC: GET /api/v2/traces/b7ad…3331/business-operations
    loop each configured definition
        BC->>OL: link(definition, FromTrace(T3))
        OL->>CL: valuesOf({T3}, definition.keys)
        alt T3 has no value of this definition
            CL-->>OL: []
            OL-->>BC: empty operation (skipped)
        else idp.login
            CL-->>OL: (T3, code=c0de…)
            OL->>CL: tracesWith([code]) → {T2, T3}
            OL->>CL: valuesOf({T2}) → as-777
            OL->>CL: tracesWith([as-777]) → {T1, T2}
            OL->>CL: valuesOf({T1}) → nothing new
            OL-->>BC: operation {T1, T2, T3}
        end
    end
    BC->>TS: summaries(all traces)
    BC-->>UI: [BusinessOperationView idp.login]
```

---

## SD-11 — UC-11 Вход в UI и поиск

```mermaid
sequenceDiagram
    autonumber
    actor E as Support engineer
    participant UI as tc-ui (browser)
    participant IDP as Corporate OIDC provider
    participant Q as tc-query-api

    E->>UI: open https://tcs.example.org
    UI->>IDP: authorize (code + PKCE challenge)
    IDP->>E: login page
    E->>IDP: credentials
    IDP-->>UI: redirect with code
    UI->>IDP: token (code + verifier)
    IDP-->>UI: access token (scope tcs.read), id token
    E->>UI: paste 4bf92f3577b34da6a3ce929d0e0e4736
    UI->>Q: GET /api/v2/traces/4bf9…4736 (Bearer)
    Q->>IDP: JWKS (cached)
    Q-->>UI: TraceView
    UI->>Q: GET /api/v2/traces/4bf9…4736/business-operations
    Q-->>UI: [idp.login · as-777 · 3 traces]
    E->>UI: click chip
    UI->>Q: GET /api/v2/business-operations/idp.login?key=idp.auth_session_id&value=as-777
    Q-->>UI: BusinessOperationView → timeline
```
