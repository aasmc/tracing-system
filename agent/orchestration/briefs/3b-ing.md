# Задание 3b-ing — шаг b фазы 3: тестовая модель ingester (пункты плана 3b-1, 3b-2)

## Цель

Существует и компилируется тестовая модель, против которой будут написаны красные тесты ingester (A-01…A-07): golden OTLP records, построенные реальным encoder starter, и фабрика invalid-record. Пока никаких тестов.

## Область работ

- Test-jar `tcs-v2/tc-ingester`, пакет `ru.aasmc.tracing.collector.testmodel.ingest` (повторить настройку test-jar tc-persistence/tc-domain).
- **3b-1 `OtlpRecords`**: строит Kafka records (`ConsumerRecord<String, byte[]>`) из вывода реального `OtlpTraceRequestEncoder` starter с headers `tcs-searchable-attribute` и timestamps записей. Зависит от модуля starter (`otlp-kafka-export-tracing-starter`, test scope) — проверить, что он публикует; если encoder не входит в API его main artifact, сообщить вместо обхода.
- **Golden files**: одна golden record на сервис IdP (T1/T2/T3 сценария IdP), хранится под `src/test/resources` (или resources test-jar), с механизмом регенерации и **diff check, проваливающим сборку при изменении кодирования starter** (тест или проверка фазы verify, сравнивающая свежезакодированные bytes с golden file). План T13: тесты starter остаются без broker; этот механизм golden — сторона фазы 3 для wire contract.
- **3b-2 фабрика `InvalidRecords`**: garbage bytes, v1 JSON record, 15-byte trace id, zero span id, `end < start` — каждая создаёт `ConsumerRecord`, который decoder должен отклонить с конкретным `RejectionReason`.
- Вне области работ: test classes (`*IT`), производственные реализации, изменения самого starter (если API starter недостаточен — сообщить).

## Контракты

- `agent/design-v2/09-implementation-plan.md` §5.2 — точные возможности.
- Ваш API 3a-ing (`DecodedRecord`, `RejectionReason`, `IngestBatchBuilder.StampedRecord`) — fixtures должны поставлять ему данные.
- Encoder и header contract starter: main sources `tcs-v2/otlp-kafka-export-tracing-starter` + его README (wire contract).
- `IdpScenario` из test-jar tc-domain для значений golden scenario.
- Форма Kafka record: key = 32 lowercase hex trace id, value = OTLP protobuf bytes, headers по README starter. Testcontainers Kafka здесь НЕ нужен (T13) — records строятся в памяти.

## Правила

- `CONVENTIONS.md` + `CLAUDE.md` обязательны (русский, самодостаточный Javadoc).
- `mvn spotless:apply`; проверка: `cd tcs-v2 && mvn verify -pl tc-ingester -am` — BUILD SUCCESS, ноль новых тестов (golden-diff check может быть `*Test`, если соответствует правилам surefire, иначе подключить как часть шага c и указать это).

## Отчёт

Записать `agent/orchestration/reports/3b-ing.md` по шаблону, вернуть дословно. Ограничение: ~40 строк.
