# Задание 7-2 — E2E совместимости с OpenTelemetry Collector

## Цель

Реализовать `CollectorCompatibilityE2EIT` в `tc-ingester` (или обоснованном существующем модуле), доказывающий совместимость 01 §3.2 с Kafka-записями реального starter.

## Требуемый тест

1. Использовать закреплённый официальный container image OpenTelemetry Collector, который действительно предоставляет `kafkareceiver` (`otel/opentelemetry-collector` или contrib при необходимости). Зафиксировать точный image/version и доступность receiver; никакого mock collector.
2. Подключить его к существующему Testcontainers Kafka. Настроить `kafkareceiver` с `topics: [otlp-traces]`, `encoding: otlp_proto`, earliest initial offset и уникальной group; экспортировать декодированные spans через текущий `debug` exporter с detailed verbosity. Никаких автоматически создаваемых application topics.
3. Сформировать реальные OTLP/protobuf bytes, созданные фактическим v2 starter/exporter (допустима golden-запись IdP), с trace-id key и searchable headers. Запускать collector через реальный жизненный цикл контейнера и использовать ограниченные ожидания, а не фиксированные sleeps.
4. Проверить, что collector декодирует хотя бы один реальный span с ожидаемым trace/span identity/service content и не выдаёт ошибок декодирования/протокола. Проверять полные логи на consumer/processor failures, а не принимать одну строку запуска как доказательство. Остановить collector и удалить временные конфигурации.
5. Полноконтекстный `*IT`, русские комментарии/DisplayName, constructor injection и гигиена артефактов. Не изменять производственный код, если только не найден и сначала не задокументирован красным тестом фактический дефект совместимости.

## Проверка/отчёт

Запустить отдельный тест, затем `cd tcs-v2 && mvn verify -pl tc-ingester -am`. Записать `agent/orchestration/reports/7-2-collector.md` с image/config, доказательствами и любым отклонением версии. Вернуть дословно. Никаких изменений KB/README, коммита или работы по фазам 7-3…7-6.
