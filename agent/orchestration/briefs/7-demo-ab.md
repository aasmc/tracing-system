# Задание 7-demo-ab — шаги a+b фазы 7-0: три бизнес-сервиса и тестовая модель

## Цель

Реализовать основу API/module/test-model утверждённого плана §9, пункт 7-0, в независимом вложенном репозитории `opentelemetry-demo`. Ровно три исполняемых бизнес-приложения; пока никакого пакета L-tests или производственной реализации Compose. Не трогать tc-ui или корневой код фазы 6.

## Область работ

1. Преобразовать `opentelemetry-demo` в parent POM ровно с `idp-service`, `account-service`, `audit-service`. Перенести/переиспользовать существующий сценарий IdP; четвёртого исполняемого приложения не остаётся. Каждый модуль напрямую использует `ru.aasmc:otlp-kafka-export-tracing-starter:0.1.0-SNAPSHOT`; документировать/собирать с необходимым TCS parent POM.
2. **idp-service API:** существующие first-factor/second-factor/token endpoints, ограниченное in-memory session/single-use hashed authorization-code state, типизированные service results и downstream clients. Controllers возвращают business failures после нормального возврата аннотированных методов, чтобы failure traces сохраняли attributes.
3. **account-service API:** контракты проверки synthetic user/password/OTP; **audit-service API:** ограниченный security-event log и контракт token/event audit. Internal DTOs не содержат raw passwords/OTPs/codes/tokens в trace attributes или logs.
4. **Call graph:** T1 idp→account→audit, T2 idp→account→audit, T3 idp→audit. Определить валидируемые base-url/connect/read-timeout properties и структуру downstream API на основе RestClient.Builder; полные проверки propagation — L-05 в следующем пакете.
5. **Correlation/annotations:** переиспользовать `idp.auth_session_id` (T1/T2), SHA-256 `oauth.authorization_code` (T2/T3), searchable `user_id`, `client_id`, `auth.factor`; non-searchable `otp.attempt`; optional audit event type. Подключить фактические методы `@TraceAttribute`/`@TraceAttributes` для этих значений без утечки секретов.
6. **Test model:** детерминированные synthetic users/workflow builder, существующий in-memory span capture, WireMock account/audit stubs с traceparent capture, fake HTTP transport hooks для тестов generator, переиспользуемые live-token/Compose helpers, если они относятся к test code. Преобразовать существующие тесты к constructor injection/русским комментариям и DisplayName; пока никаких новых L-tests.

## Правила/проверка

- Соглашения Java/Spring, -Werror/Spotless/JaCoCo, никаких Optional parameters/fields, никакого field injection. Сервисы остаются независимо исполняемыми с различными service.name.
- Не добавлять в этом пакете Compose/images/generator implementation/README; не создавать commit в любом репозитории, не изменять KB и не начинать существующие 7-1…7-6.
- Запустить demo `mvn verify` и существующие тесты, при необходимости сначала установить необходимые starter+parent. Зафиксировать module/test counts и нерешённые live dependencies.
- Записать `agent/orchestration/reports/7-demo-ab.md` в корневом репозитории и вернуть дословно.
