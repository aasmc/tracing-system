# Задание 7-propagation — исправление распределённого W3C propagation L-05

## Подтверждённый красный gate

`IdpDownstreamIT.traceparentBelongsToEachCurrentServerTrace` и `AccountDownstreamIT.auditReceivesCurrentAccountTrace` оба наблюдают `traceparent=null` на первом реальном RestClient/WireMock hop. Все остальные L-01…L-04 и timeout/error tests зелёные. Ни одну проверку нельзя ослаблять.

## Требуемая работа

1. Диагностировать фактически отсутствующие auto-configuration/instrumentation в текущей цепочке зависимостей Boot 4.1/OpenTelemetry/RestClient. Подтвердить по effective dependencies и runtime beans, а не предполагать наличие распространённой библиотеки.
2. Внести наименьшее стандартное производственное исправление, общее для всех трёх сервисов. Предпочесть поддерживаемую фреймворком интеграцию Observation/OpenTelemetry ручному копированию входящего header. Не добавлять unmanaged dependency/version.
3. Доказать, что и IdP→account→audit, и account→audit выдают допустимый W3C `traceparent`, чей trace id равен текущему server span, а downstream server spans используют ту же трассу. Сохранить timeout/error mapping и существующий custom starter export.
4. Запустить оба propagation IT и полный `opentelemetry-demo ./mvnw verify` до зелёного состояния со Spotless/coverage. Не добавлять test-only production workaround и не логировать секреты.
5. Записать корневой `agent/orchestration/reports/7-propagation.md` с root cause, dependency/config change и точными тестами. Вернуть дословно. Никаких commit/KB/README/фаз 7-1…7-6. Live Compose должен пересобрать images и повторно выполнить затронутые проверки после этого исправления.
