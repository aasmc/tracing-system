package ru.aasmc.tracing.collector.domain.trace;

import java.util.Objects;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue;
import ru.aasmc.tracing.collector.domain.attribute.Attributes;

/**
 * OTLP-ресурс группы спанов: процесс, породивший их (имя сервиса, экземпляр, хост, …).
 *
 * @param attributes атрибуты ресурса
 * @param schemaUrl URL схемы OpenTelemetry, которой следуют атрибуты; {@code ""}, если её нет
 */
public record Resource(Attributes attributes, String schemaUrl) {

    /** Имя сервиса, предписанное OpenTelemetry, когда у ресурса его нет. */
    public static final String UNKNOWN_SERVICE = "unknown_service";

    public Resource {
        Objects.requireNonNull(attributes, "attributes");
        Objects.requireNonNull(schemaUrl, "schemaUrl");
    }

    /** Строковый атрибут {@code service.name}; {@link #UNKNOWN_SERVICE}, если он отсутствует, пуст или не строка. */
    public String serviceName() {
        if (attributes.get("service.name").orElse(null) instanceof AttributeValue.StringValue(String name)
                && !name.isEmpty()) {
            return name;
        }
        return UNKNOWN_SERVICE;
    }
}
