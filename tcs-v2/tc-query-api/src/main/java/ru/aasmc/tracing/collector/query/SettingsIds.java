package ru.aasmc.tracing.collector.query;

import java.util.UUID;

/** Разбор идентификатора настройки с выделенным машинно-читаемым кодом ошибки. */
final class SettingsIds {

    private SettingsIds() {}

    static UUID parse(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException exception) {
            throw new QueryViolationException(
                    QueryErrorCode.INVALID_SETTINGS_ID, "settings id is not a valid UUID: " + value, exception);
        }
    }
}
