# Задание 7-demo-c — красные тесты L-01…L-05 фазы 7-0

## Цель

Добавить реальные полноконтекстные Java integration tests против завершённых API трёх сервисов. Зафиксировать причины красного состояния и green-on-entry; в этом пакете никаких производственных исправлений.

- **L-01 idp-service:** полный трёхшаговый flow, invalid password/OTP/expired session/replayed code и downstream statuses, ограниченный state, hashed/single-use code, точные typed annotation values/searchability и отсутствие секретов в spans/logs.
- **L-02 account-service:** valid/invalid password и OTP, типизированные normal results, собственные annotations, детерминированные users и отсутствие утечки credentials.
- **L-03 audit-service:** login/token events, неизменяемый snapshot/ограниченный state, точные annotations и отсутствие утечки raw code/token.
- **L-04 каждый модуль:** обнаружение реального `KafkaSpanExporter` bean через фактический starter и правильные `service.name`/default separation. Использовать recording Kafka producer/test fixture, не утверждая здесь наличие broker E2E.
- **L-05 propagation/errors:** реальные RestClient calls к WireMock account/audit доказывают, что W3C `traceparent` принадлежит ожидаемой текущей трассе на каждом hop; delayed downstream → настроенный 504, error/unavailable → правильный 502/typed result; никакого создания неинструментированного `RestClient`.

## Правила

- Полноконтекстные `*IT`, constructor injection, русские комментарии/DisplayName, ограниченный Awaitility, реальные starter/RestClient, WireMock только для downstream servers. Никаких MockitoBean/field injection/plain unit classes вне принятых соглашений.
- Сохранить границу трёх модулей и всё существующее зелёное executable smoke behaviour. Никаких Compose/generator/README/KB/commit/фаз 7-1…7-6.
- Запускать каждый новый тест красным там, где поведение отсутствует, и честно фиксировать green-on-entry. Не ослаблять assertions и не реализовывать производственные исправления.

## Отчёт

Запустить отдельные тесты и demo `./mvnw verify`; записать корневой `agent/orchestration/reports/7-demo-c.md` с точными counts/red reasons и оставшейся live-работой. Вернуть дословно.
