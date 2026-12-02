package ru.aasmc.tracing.collector.domain.trace;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.aasmc.tracing.collector.testmodel.domain.AttributesBuilder.attributes;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.aasmc.tracing.collector.domain.attribute.Attributes;

class ResourceTest {

    @Test
    @DisplayName("the service name is the service.name attribute")
    void given_serviceNameAttribute_when_serviceName_then_itsValue() {
        Resource resource = new Resource(
                attributes()
                        .put("service.name", "idp-gateway")
                        .put("host.name", "node-1")
                        .build(),
                "");

        assertThat(resource.serviceName()).isEqualTo("idp-gateway");
    }

    @Test
    @DisplayName("without a usable service.name the service is unknown_service")
    void given_noUsableServiceName_when_serviceName_then_unknownService() {
        assertThat(new Resource(Attributes.empty(), "").serviceName()).isEqualTo("unknown_service");
        assertThat(new Resource(attributes().put("service.name", "").build(), "").serviceName())
                .isEqualTo("unknown_service");
        assertThat(new Resource(attributes().put("service.name", 42).build(), "").serviceName())
                .isEqualTo("unknown_service");
    }
}
