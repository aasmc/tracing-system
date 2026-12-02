package ru.aasmc.tracing.collector.ingest.decode;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import ru.aasmc.tracing.collector.domain.trace.Resource;

/**
 * Один элемент {@code ResourceSpans} разобранной записи: ресурс, его исходная protobuf-кодировка и спаны по
 * областям видимости.
 *
 * @param resource ресурс домена: атрибуты и schema URL
 * @param encodedResource исходные байты сообщения {@code Resource} — вход функции хеширования ресурса; хеш
 *     считается по ним, а не по пересобранному сообщению, чтобы совпадать с продюсером
 * @param scopes спаны, сгруппированные по области видимости инструментации
 */
public record DecodedResourceSpans(Resource resource, byte[] encodedResource, List<DecodedScopeSpans> scopes) {

    public DecodedResourceSpans {
        Objects.requireNonNull(resource, "resource");
        encodedResource = encodedResource.clone();
        scopes = List.copyOf(scopes);
    }

    @Override
    public byte[] encodedResource() {
        return encodedResource.clone();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof DecodedResourceSpans that
                && resource.equals(that.resource)
                && Arrays.equals(encodedResource, that.encodedResource)
                && scopes.equals(that.scopes);
    }

    @Override
    public int hashCode() {
        return Objects.hash(resource, Arrays.hashCode(encodedResource), scopes);
    }
}
