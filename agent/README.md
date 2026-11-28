# Trace Collector System — design documents

| Version | Directory | Summary |
|---|---|---|
| **v2 (current)**, code in `tcs-v2/` | [design-v2](design-v2/README.md) | Plain OTLP/protobuf on Kafka, one-hour retention in PostgreSQL, search by trace id, span id and `@TraceAttribute(s)` attributes, query-time business operation linking, no enrichment |
| v1 (superseded), code in `tcs-v1/` (frozen) | [design-v1](design-v1/README.md) | Starter-specific `TraceMessage` JSON, runtime-defined enrichment sources, two-tier retention (7 d full + 90 d digest), persisted business operations; includes the original brief `trace-collector-design-prompt.md` |
