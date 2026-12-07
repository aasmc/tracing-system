package ru.aasmc.tracing.collector.opensearch.migrator;

import java.util.regex.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Параметры ownership создаваемой схемы. Префикс отделяет ресурсы приложения от изолированных тестовых resources
 * и ограничен lowercase-форматом, чтобы его нельзя было использовать как wildcard или произвольное имя index.
 *
 * @param prefix обязательный после нормализации префикс всех templates, indices и aliases; по умолчанию {@code tc}.
 *               Допускаются строчные буквы, цифры и дефисы, первым символом должна быть буква
 */
@ConfigurationProperties("tcs.opensearch.schema")
public record OpenSearchMigratorProperties(String prefix) {

    private static final Pattern PREFIX = Pattern.compile("[a-z][a-z0-9-]*");

    /**
     * Подставляет production prefix по умолчанию и отклоняет небезопасное имя семейства.
     *
     * @throws IllegalArgumentException если prefix после подстановки не соответствует lowercase-формату
     */
    public OpenSearchMigratorProperties {
        if (prefix == null || prefix.isBlank()) {
            prefix = "tc";
        }
        if (!PREFIX.matcher(prefix).matches()) {
            throw new IllegalArgumentException("tcs.opensearch.schema.prefix must be a lowercase index prefix");
        }
    }
}
