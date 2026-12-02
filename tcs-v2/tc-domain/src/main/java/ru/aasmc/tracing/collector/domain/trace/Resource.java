package ru.aasmc.tracing.collector.domain.trace;

import java.util.Objects;
import ru.aasmc.tracing.collector.domain.attribute.AttributeValue;
import ru.aasmc.tracing.collector.domain.attribute.Attributes;

/**
 * The OTLP resource of a group of spans: the process that produced them (service name, instance, host, …).
 *
 * @param attributes resource attributes
 * @param schemaUrl the OpenTelemetry schema URL the attributes follow; {@code ""} when there is none
 */
public record Resource(Attributes attributes, String schemaUrl) {

    /** The service name OpenTelemetry prescribes when a resource has none. */
    public static final String UNKNOWN_SERVICE = "unknown_service";

    public Resource {
        Objects.requireNonNull(attributes, "attributes");
        Objects.requireNonNull(schemaUrl, "schemaUrl");
    }

    /** The string attribute {@code service.name}; {@link #UNKNOWN_SERVICE} when it is missing, empty or not a string. */
    public String serviceName() {
        if (attributes.get("service.name").orElse(null) instanceof AttributeValue.StringValue(String name)
                && !name.isEmpty()) {
            return name;
        }
        return UNKNOWN_SERVICE;
    }
}
