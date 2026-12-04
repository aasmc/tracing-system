# Задание 6-contract — исправление OpenAPI nullability, обнаруженной фазой 6

## Цель

UI обнаружил, что канонические/runtime OpenAPI schemas не выражают JSON nullability, уже присутствующую в реальных ответах R. Исправить этот backend contract в рамках границы интеграции фазы 6; поведение runtime JSON не изменяется.

## Требуемая работа

1. Проверить фактические query view records и ответы R-tests: как минимум nullable `nextCursor`, operation `start`/`end`, root fields при rootSpanFound=false, parent span id, resource/scope fields и любой другой явно nullable view component. Не угадывать: использовать Java declarations и существующий IT JSON.
2. Сделать так, чтобы и сгенерированные runtime schemas, и канонический YAML выражали эти nulls с помощью правильной идиомы версии OpenAPI. Предпочесть общее annotations-aware/customizer-решение скрытию проблемы в UI fixtures. Сохранить required/non-nullable fields и все существующие semantic extensions/error responses.
3. Расширить `OpenApiIT` явными nullable/non-nullable assertions для каждого затронутого schema field; сохранить byte parity. Регенерировать канонический YAML из runtime, никогда не редактировать вручную.
4. Запустить отдельные query-api tests, spotless и полный `tcs-v2 mvn verify` с coverage gates. Зафиксировать точные итоги.
5. Записать `agent/orchestration/reports/6-contract.md`; никаких commit, обновления KB или фазы 7. После этого исполнитель UI регенерирует client и удалит fixture-only nullability casts.
