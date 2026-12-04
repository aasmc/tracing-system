# Задание 4-review-fix — исправление замечаний независимого ревью фазы 4

## Цель

Исправить все семь замечаний в `reports/4-review.md` с регрессионными тестами. Предыдущий 10-run gate теперь недействителен для финального diff и должен быть повторён оркестратором после этого пакета.

## Необходимые изменения

1. **Параллелизм:** настроить batch container factory через Boot configurer/properties и установить `spring.kafka.listener.concurrency: 8`, сохранив batch AckMode/error handler. Добавить проверку реального listener-container, что concurrency равен 8 в производственной конфигурации (меньшие test-specific values допустимы только при явном override).
2. **Метрики replay:** реализовать выбранную оркестратором **семантику at-least-once processing**, а не delivery receipts. Counters/timer/size считают успешно закоммиченные delivery attempts, а не уникальные вставленные rows; failed transactional attempts ничего не считают. Расширить M-03 проверкой отсутствия duplicate DB/DLQ rows и намеренного увеличения processing-counter после replay. Обновить соответствующие Javadoc и design 03 §3.11 краткой формулировкой отклонения.
3. **Gauge:** ограничить `tcs.partitions.ahead` значением `max(0, seconds)`. Протестировать future coverage, exhausted coverage, отсутствие partitions и DB unavailable без нарушения meter scrape.
4. **Длительности:** отклонять нулевые/отрицательные и положительные короче миллисекунды `dead-letter-send-timeout` и `retry-max-interval` во время binding. Расширить `IngesterPropertiesBindingTest` для каждой границы и допустимого контрольного 1 ms.
5. **Доказательство M-06:** добавить test-only lifecycle/assignment observer, доказывающий завершение startup maintenance до listener polling/assignment; тест не должен быть выполним только за счёт восстановления 23514. Также доказать, что исключение startup-maintenance предотвращает запуск listener. Сохранить реальный fresh-schema end-to-end test.
6. **Асинхронные роли:** сделать так, чтобы ingester test datasource по умолчанию использовал `tc_ingester`, когда у worker thread нет явного override `TestRoles`. Сохранить явные fixture overrides и независимые superuser probes; не использовать InheritableThreadLocal. Добавить проверку из фактического пути listener/scheduler, что `current_user`/`current_role` равен `tc_ingester` (допустим временный test-only observer/repository query; только named JDBC).
7. **Counters M-07:** проверять точные значения до/после для обоих `table=span` и `table=trace_attribute`; добавить проверки отсутствия увеличения в сценарии lock-timeout/rollback.

## Ограничения

- TDD: запускать каждый новый/усиленный regression красным на старом поведении там, где практично, и фиксировать причину красного состояния.
- Не ослаблять существующие assertions, не создавать mock containers, не вводить InheritableThreadLocal и не добавлять таблицу delivery-receipt.
- Русские comments/Javadoc/DisplayName, constructor injection, text blocks, named JDBC, Optional return-only.
- Никакой работы фазы 5 и никакого изменения knowledge-base в этом пакете.

## Проверка/отчёт

- Отдельные M/property tests, `mvn spotless:apply`, затем полный `cd tcs-v2 && mvn verify` с coverage gates.
- Записать `agent/orchestration/reports/4-review-fix.md` по шаблону с причинами красного состояния, точными итогами и отклонениями. Вернуть дословно. Не запускать 10-times gate и не создавать commit.
