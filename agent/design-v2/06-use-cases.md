# 06 — TCS v2: Use Cases

**Related documents:** [02 High-level design](02-high-level-design.md) · [03 Low-level design](03-low-level-design.md) · [04 Storage](04-storage-design.md) · [07 Sequence diagrams](07-sequence-diagrams.md)

---

## 1. Actors

| Actor | Description |
|---|---|
| **Service developer** | Instruments a Spring Boot service with the starter and `@TraceAttribute(s)`. |
| **Instrumented service** | Produces OTLP records to `otlp-traces` at runtime. |
| **Support engineer** (analyst) | Looks up traces in the UI by trace id, span id, user id, client id, and follows business operations. |
| **TCS operator** | Deploys TCS, sets configuration (window, definitions), watches metrics, handles the DLQ. |
| **Clock** | Drives partition maintenance in `tc-ingester`. |

## 2. Use-case diagram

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

## 3. Global targets

| Target | Value |
|---|---|
| Freshness | p95 ≤ 10 s from Kafka append to queryable |
| Trace by id | p95 < 500 ms (≤ 10 000 spans) |
| Span by id | p95 < 300 ms |
| Attribute search | p95 < 1 s |
| Business operation | p95 < 1 s (≤ 200 traces) |
| Retention | 60–70 min with defaults |

## 4. The Identity Provider example used throughout

An end user `u-42` logs into the book store (`client_id = bookstore`) through the IdP. Three HTTP requests produce three traces:

| Trace | Request | Services | `@TraceAttribute`s set |
|---|---|---|---|
| **T1** `4bf92f3577b34da6a3ce929d0e0e4736` | `POST /login` (password, first factor) | `idp-gateway` → `idp-auth-service` → `idp-user-store` | `user_id=u-42`, `client_id=bookstore`, `auth.factor=PASSWORD`, `idp.auth_session_id=as-777` |
| **T2** `0af7651916cd43dd8448eb211c80319c` | `POST /login/otp` (second factor, SMS) | `idp-gateway` → `idp-auth-service` → `idp-sms-sender` | `user_id=u-42`, `auth.factor=SMS`, `idp.auth_session_id=as-777`, `oauth.authorization_code=c0de…` (SHA-256 of the code) |
| **T3** `b7ad6b7169203331b7ad6b7169203331` | `POST /oauth/token` (code exchange by the book store backend) | `idp-gateway` → `idp-token-service` | `client_id=bookstore`, `user_id=u-42`, `oauth.authorization_code=c0de…` |

T1 and T3 share no value directly; T2 bridges them. Configuration in `tc-query-api`:

```yaml
tcs:
  business-operations:
    definitions:
      - name: idp.login
        description: One end-user login at the IdP — password, second factor, code-to-token exchange
        keys: [idp.auth_session_id, oauth.authorization_code]
```

---

## 5. Use-case specifications

### UC-01 — Ingest OTLP trace records

| Field | Value |
|---|---|
| **Primary actor** | Instrumented service (via the starter) |
| **Trigger** | `BatchSpanProcessor` exports a batch (every 5 s or 512 spans). |
| **Preconditions** | Topic `otlp-traces` exists; partitions exist for the current time (UC-04). |
| **Sequence** | [SD-01](07-sequence-diagrams.md#sd-01--uc-01-ingest-one-poll-batch), [SD-00](07-sequence-diagrams.md#sd-00--uc-12-producer-path-inside-a-service) |

**Main success scenario**

1. `idp-auth-service` finishes the T2 server span. The exporter groups the batch by trace id and sends one record for T2: key `0af7651916cd43dd8448eb211c80319c`, value = `ExportTraceServiceRequest` with one `ResourceSpans` (`service.name = idp-auth-service`) and 6 spans, headers `tcs-searchable-attribute: user_id`, `…: auth.factor`, `…: idp.auth_session_id`, `…: oauth.authorization_code`.
2. A `tc-ingester` consumer polls a batch of 500 records including this one (record timestamp 09:15:31.600Z).
3. It checks the timestamp: not expired (expiry boundary 08:10), not in the future.
4. It decodes the value and validates ids and times.
5. It builds rows: 1 resource (hash `0x5c1e…`), 6 spans, and attribute rows only for the four declared keys: on the span that carries them, `user_id=u-42`, `auth.factor=SMS`, `idp.auth_session_id=as-777`, `oauth.authorization_code=c0de…`.
6. In one transaction it upserts the resource (skipped: fresh in the cache), inserts spans and attribute rows with `ON CONFLICT DO NOTHING`, and commits.
7. The container commits the offsets of the batch.
8. T2 is queryable (UC-05, UC-07) — typically 1–6 s after the span ended (export delay + poll).

**Alternative and exception flows**

- **1a. The record contains no searchable keys.** No headers; only `span` and `resource` rows.
- **1b. The service does not use the starter** (e.g. an OTel Collector writes to the topic). There are no headers; only keys in `tcs.indexing.additional-keys` are indexed.
- **3a. Record older than the window** → UC-04 alternative 2a.
- **3b. Record timestamp more than `future-timestamp-tolerance` ahead** (CreateTime with a broken producer clock) → DLQ with `FUTURE_TIMESTAMP` (UC-03).
- **4a. Undecodable or invalid** → UC-03.
- **6a. PostgreSQL unavailable.** The transaction fails; the error handler retries the batch with back-off up to 30 s; nothing is committed; Kafka buffers. When PostgreSQL returns, ingestion catches up at the maximum rate.
- **6b. No partition for a row (`23514`).** The listener ensures partitions and the batch is retried (UC-04).
- **Partial traces.** T2's `idp-sms-sender` spans arrive in another record, possibly in another poll batch or seconds later. They are written independently; the trace is assembled when read.

**Postconditions**

- Every span of the batch is stored exactly once; searchable values are indexed; offsets are committed after the database commit.

**Business rules**

- BR-01-1: Only declared keys are indexed (02 ADR-05). Other attributes are stored but not searchable.
- BR-01-2: The partition time is the record timestamp, not the span time (02 ADR-03).
- BR-01-3: A key-vs-payload mismatch is counted, not rejected.

---

### UC-02 — Replay and duplicates are harmless

| Field | Value |
|---|---|
| **Primary actor** | TCS operator (deliberate replay) or the system (crash between database commit and offset commit) |
| **Trigger** | `kafka-consumer-groups --reset-offsets --to-datetime …` for group `tc-ingester`, or a rebalance after a crash. |
| **Sequence** | [SD-02](07-sequence-diagrams.md#sd-02--uc-02-replay-after-a-crash-between-database-commit-and-offset-commit) |

**Main success scenario**

1. An ingester pod commits a transaction and dies before committing offsets.
2. Another consumer receives the same records (same partitions, offsets, timestamps).
3. It builds identical rows; `received_at` equals the Kafka timestamp, so `span_uk` and `trace_attribute_uk` conflict; nothing is inserted.
4. Offsets are committed.

**Alternatives**

- **Operator replay of the last hour** (e.g. after restoring PostgreSQL, 04 §13). Records still in the window are written (or skipped as duplicates); older ones are counted as expired.

**Postconditions**: the set of rows is the same as without the replay.

---

### UC-03 — Poison record to DLQ

| Field | Value |
|---|---|
| **Primary actor** | System |
| **Trigger** | A record cannot be decoded or fails validation. |
| **Sequence** | [SD-03](07-sequence-diagrams.md#sd-03--uc-03-poison-record-to-the-dlq) |

**Main success scenario**

1. A record's value is a v1 `TraceMessage` JSON (a service still on the old starter).
2. `ExportTraceServiceRequest.parseFrom` throws `InvalidProtocolBufferException`.
3. The ingester publishes the original key and value to `otlp-traces.dlq` with headers `tcs-dlq-reason=UNDECODABLE`, `tcs-dlq-exception=<message>`, `tcs-dlq-source-partition`, `tcs-dlq-source-offset`, and waits for the acknowledgement.
4. The rest of the batch is written normally; offsets are committed.
5. `tcs.ingest.records{outcome=dead_letter}` increments; the operator is alerted.

**Alternatives**

- **2a. Invalid id length or all-zero id** → `INVALID_ID`. **2b. `end < start`** → `INVALID_TIME`. **2c. Timestamp too far ahead** → `FUTURE_TIMESTAMP`.
- **3a. DLQ unavailable.** The send times out; the batch fails and is retried (no record is lost; the poison record may be published twice).
- **Re-drive.** After fixing the producer or TCS, the operator replays DLQ records into `otlp-traces` with a standard tool (e.g. `kcat`); TCS has no re-drive endpoint in v2.

**Business rules**: BR-03-1: one invalid span rejects the whole record.

---

### UC-04 — Retention and partition management

| Field | Value |
|---|---|
| **Primary actor** | Clock (`PartitionMaintainer`, every minute, one instance via advisory lock) |
| **Preconditions** | Configuration `tcs.retention.*` (defaults: window 1 h, width 10 min, ahead 30 min, grace 1 min, lock timeout 2 s). |
| **Sequence** | [SD-04](07-sequence-diagrams.md#sd-04--uc-04-partition-maintenance) |

**Main success scenario** (now = 10:47:00Z)

1. Each of the following steps runs in its own transaction that first takes `pg_try_advisory_xact_lock`; an instance that does not get the lock skips the step.
2. `tc.ensure_partitions(09:40, 11:17, 10 min)` creates partitions up to `[11:10, 11:20)` for `span` and `trace_attribute` (those that do not exist yet).
3. `tc.drop_partitions_ending_before(09:40, 2 s)` drops `span_p20261128t093000` and `trace_attribute_p20261128t093000` and commits at once, releasing the parents.
4. Only after a successful drop: `tc.delete_resources_last_seen_before(09:30)` removes resources of services that stopped sending, and
5. `tc.analyze_data_tables()` refreshes planner statistics of the parents and partitions (same transaction as step 4).
6. `tcs.partitions.ahead` reports 30 min.

**Alternatives**

- **2a. Expired records arrive** (an ingester outage longer than the window, then catch-up). Records with timestamp < 09:40 are counted in `tcs.ingest.records{outcome=expired}` and skipped; their offsets are committed.
- **3a. The drop cannot get its lock within 2 s** (a long query on the parent). The function fails; the transaction rolls back; the next run retries. An alert fires after 3 consecutive failures.
- **First start on an empty schema.** The migrator has created the first partitions; the maintainer also runs before the listener starts.
- **Width changed from 10 to 5 min.** New partitions continue from the newest upper bound with 5 min width; old ones are dropped on schedule.
- **Window changed from 1 h to 2 h.** Takes effect at the next run: nothing is dropped until data is 2 h old. Disk usage doubles (04 §9.3).

**Postconditions**: partitions exist from the expiry boundary to `now + ahead`; nothing older than `now − window − grace − width` remains.

---

### UC-05 — Get trace by id

| Field | Value |
|---|---|
| **Primary actor** | Support engineer (UI) |
| **Trigger** | A trace id from a log line, an error report, or a search result. |
| **Sequence** | [SD-05](07-sequence-diagrams.md#sd-05--uc-05-get-trace-by-id) |

**Main success scenario**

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

(12 further spans omitted.)

**Alternatives**

- **Not found** → `404 TRACE_NOT_FOUND`, detail "not found within the retention window of 1 h".
- **Invalid id** (`0af7…` with 31 characters) → `400 INVALID_TRACE_ID`.
- **Root fragment expired or not yet arrived** → `rootSpanFound = false`; the UI shows "partial trace".
- **More than 10 000 spans** → first 10 000 by start time, `truncated = true`.

---

### UC-06 — Find trace by span id

| Field | Value |
|---|---|
| **Primary actor** | Support engineer |
| **Trigger** | A span id from a log line (`spanId` in the MDC) or another tool. |
| **Sequence** | [SD-06](07-sequence-diagrams.md#sd-06--uc-06-find-trace-by-span-id) |

**Main success scenario**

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

The UI navigates to `/traces/0af7651916cd43dd8448eb211c80319c?span=00f067aa0ba902b7` and highlights the span.

**Alternatives**: no match → empty list, UI says "not found within 1 h"; several matches → the UI lists them.

---

### UC-07 — Search traces by attributes

| Field | Value |
|---|---|
| **Primary actor** | Support engineer |
| **Trigger** | "User u-42 says login to the book store failed around 09:15." |
| **Sequence** | [SD-07](07-sequence-diagrams.md#sd-07--uc-07-search-traces-by-attributes) |

**Main success scenario**

```http
GET /api/v2/traces?attr.user_id=u-42&attr.client_id=bookstore&from=2026-11-28T09:00:00Z&limit=20
```

1. The API parses two criteria and the time range.
2. It finds traces having both `user_id=u-42` and `client_id=bookstore` (T1 and T3; T2 has no `client_id`).
3. It loads the summaries of the page.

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

4. The engineer opens T1 and, from there, the `idp.login` operation (UC-10), which brings in T2.

**Alternatives**

- **No criterion** → `400 NO_CRITERIA` (trace id and span id lookups have their own endpoints).
- **`from` before the window** → clamped; response header `Warning: 299 - "from clamped to the retention window start 2026-11-28T08:10:00Z"`.
- **Key not searchable** (e.g. `attr.http.route=/login`): no rows exist, so the result is empty. The UI's key selector offers only keys seen in the window (UC-08), which prevents this in practice.
- **Too broad** (`attr.auth.factor=SMS` over an hour) → may hit the 5 s timeout → `503 QUERY_TIMEOUT` "add another criterion or narrow the time range".
- **Next page** → `cursor=<nextCursor>`.

**Business rules**: BR-07-1: criteria are AND-ed; BR-07-2: values match exactly as canonical text (04 §5.3); BR-07-3 (changed, Phase 3 review): results are ordered by trace id, descending — a stable order, because matching-span aggregates mutate under late-arriving spans and moved traces across page cursors.

---

### UC-08 — Discover searchable keys

| Field | Value |
|---|---|
| **Primary actor** | Support engineer (UI autocomplete); service developer (checking that a new key works) |
| **Sequence** | [SD-08](07-sequence-diagrams.md#sd-08--uc-08-discover-searchable-keys) |

**Main success scenario**

```http
GET /api/v2/attribute-keys
```

```json
["auth.factor", "client_id", "idp.auth_session_id", "oauth.authorization_code", "user_id"]
```

**How a key becomes searchable** (developer view):

1. Annotate a method: `@TraceAttribute(key = "order_id", value = "id")` (UC-12). `searchable` defaults to `true`.
2. Deploy. The first span carrying `order_id` is exported with header `tcs-searchable-attribute: order_id`.
3. Within seconds `order_id` appears in `/attribute-keys`. No TCS change is needed.

Alternatives: keys set without the annotation are made searchable with `tcs.tracing.searchable-attribute-keys` (starter) or `tcs.indexing.additional-keys` (TCS); baggage tag fields are searchable automatically.

---

### UC-09 — View a business operation

| Field | Value |
|---|---|
| **Primary actor** | Support engineer |
| **Trigger** | "Show me the whole login of session `as-777`." |
| **Preconditions** | Definition `idp.login` is configured; T1, T2, T3 are within the window. |
| **Sequence** | [SD-09](07-sequence-diagrams.md#sd-09--uc-09-idp-login-walk-t1-t2-t3) |

**Main success scenario**

```http
GET /api/v2/business-operations/idp.login?key=idp.auth_session_id&value=as-777
```

1. The API validates that `idp.login` exists and that `idp.auth_session_id` is one of its keys.
2. **Round 1.** Traces with `idp.auth_session_id=as-777` → {T1, T2}. Values of the definition's keys on T1, T2 → `as-777` (known), `oauth.authorization_code=c0de…` (new).
3. **Round 2.** Traces with `oauth.authorization_code=c0de…` → {T2, T3}; T3 is new. Values on T3 → `c0de…` (known): no new values, the walk ends.
4. Summaries of T1, T2, T3 are loaded and ordered by start.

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

The UI shows the three traces on one time axis (first factor → second factor → token exchange) with a 38 s span.

**Alternatives**

- **Start from the alias**: `?key=oauth.authorization_code&value=c0de…` finds {T2, T3}, then `as-777` → T1. Same result.
- **T3 arrived before T2** (or T2's fragment with the code is still in flight): starting from `as-777` returns {T1, T2} only until that fragment is stored; the next request includes T3. No merge step is needed because nothing is persisted.
- **T1 expired** (the login took longer than the window, or is looked at later): the result has T2, T3; `primaryValues` still contains `as-777` (from T2).
- **Hub value**: a mistakenly configured key such as `client_id` would connect thousands of traces. The walk stops after `max-traces` (200): `truncated = true`, UI banner "operation truncated — check the definition's keys".
- **Unknown definition** → `404 UNKNOWN_DEFINITION`. **Foreign key** → `400 KEY_NOT_IN_DEFINITION`.
- **No trace has the value** → `200` with empty `traces`.

**Business rules**

- BR-09-1: Linking is computed at query time from the attribute index (02 ADR-06).
- BR-09-2: Only the definition's keys are followed; definitions never mix.
- BR-09-3: The operation has errors if any of its traces has an error span.

---

### UC-10 — Business operations of a trace

| Field | Value |
|---|---|
| **Primary actor** | Support engineer (trace view) |
| **Sequence** | [SD-10](07-sequence-diagrams.md#sd-10--uc-10-business-operations-of-a-trace) |

**Main success scenario**

```http
GET /api/v2/traces/b7ad6b7169203331b7ad6b7169203331/business-operations
```

1. For each configured definition, the walk starts from T3.
2. `idp.login`: T3's values → `c0de…` → {T2, T3} → `as-777` → {T1} → nothing new. Result: T1, T2, T3.
3. Definitions for which T3 has no value are omitted.

Response: a list with one `BusinessOperationView` as in UC-09. The trace view shows a chip "idp.login · as-777 · 3 traces" linking to the operation page.

---

### UC-11 — Use the UI

| Field | Value |
|---|---|
| **Primary actor** | Support engineer |
| **Sequence** | [SD-11](07-sequence-diagrams.md#sd-11--uc-11-ui-login-and-search) |

**Main success scenario**

1. The engineer opens `https://tcs.example.org`; `oidc-client-ts` redirects to the corporate IdP (Authorization Code + PKCE) and returns with tokens.
2. On the search page they paste a 32-character id → trace view (UC-05); a 16-character id → span lookup (UC-06); or add attribute rows with key autocomplete (UC-08) → results (UC-07).
3. In the trace view they expand spans in the waterfall, open span details (attributes, events, links, resource), and follow a business operation chip (UC-10) to the operation timeline (UC-09).

**Alternatives**: token expired → silent renew, else re-login; `403` (missing `tcs.read`) → "no access" page; `503 QUERY_TIMEOUT` → inline message with the hint.

---

### UC-12 — Annotate methods with `@TraceAttributes`

| Field | Value |
|---|---|
| **Primary actor** | Service developer |
| **Preconditions** | The service depends on `otlp-kafka-export-tracing-starter` 0.1.x. |
| **Sequence** | [SD-00](07-sequence-diagrams.md#sd-00--uc-12-producer-path-inside-a-service) |

**Main success scenario**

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

1. `verify` returns `SecondFactorResult(userId="u-42", factor=SMS, authorizationCode="…")`.
2. The interceptor evaluates the five expressions against the result (root) and the arguments, and sets `user_id`, `auth.factor`, `idp.auth_session_id`, `oauth.authorization_code` as strings and `otp.attempt` as an int on `Span.current()`.
3. It adds the four searchable keys to `SearchableAttributeKeys`.
4. When the span is exported, its record carries four `tcs-searchable-attribute` headers.

**Alternatives**

- **Repeated form**: five `@TraceAttribute` annotations directly on the method — identical behaviour.
- **Method throws**: no attributes are set; the exception propagates unchanged.
- **Method returns `null`**: expressions using only arguments (`#sessionId`) are applied; those reading the result are skipped (DEBUG log).
- **Expression error** (typo `userid`): WARN log with key, expression and method; other attributes are still set; the method's result is returned.
- **Existing single `@TraceAttribute(key, value)` usages** keep working unchanged.

---

## 6. Traceability

### 6.1 Requirements to use cases, components and tables

| FR | Use cases | Components | Tables |
|---|---|---|---|
| FR-01, FR-02 | UC-01 | `OtlpRecordListener`, `IngestService`, `SpanBatchWriter` | `span`, `resource`, `trace_attribute` |
| FR-03 | UC-02 | `SpanBatchWriter` | unique keys with `received_at` |
| FR-04 | UC-03 | `OtlpRecordDecoder`, `DeadLetterPublisher` | — |
| FR-05 | UC-04 | `PartitionMaintainer`, `RetentionWindow` | `data_partition`, partition functions |
| FR-06 | UC-05 | `TraceAssembler`, `TraceReader` | `span`, `resource` |
| FR-07 | UC-06 | `TraceReader` | `span` (`span_span_id_idx`) |
| FR-08, FR-09 | UC-07, UC-08, UC-01 | `AttributeSearch`, `SearchableKeySelector` | `trace_attribute` |
| FR-10 | UC-09, UC-10 | `OperationLinker`, `TraceAttributeLinks` | `trace_attribute` |
| FR-11 | UC-08, UC-09 | `SearchController`, `BusinessOperationController` | `trace_attribute` |
| FR-12 | UC-11 | `tc-ui` | — |
| FR-13, FR-14 | UC-12 | starter: `KafkaSpanExporter`, `TraceAttributeInterceptor` | — |

### 6.2 Use cases to sequence diagrams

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
