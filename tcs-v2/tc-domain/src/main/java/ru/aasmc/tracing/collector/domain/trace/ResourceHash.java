package ru.aasmc.tracing.collector.domain.trace;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Идентифицирует ресурс по его содержимому, чтобы каждый отличный ресурс хранился один раз, а спаны ссылались на
 * него этим значением.
 *
 * @param value первые 8 байт дайджеста SHA-256 как знаковый long
 */
public record ResourceHash(long value) {

    /**
     * Хеш ресурса: SHA-256 от длины {@code encodedResource} (4 байта, big-endian), самих байтов и UTF-8-байтов
     * {@code schemaUrl}. Префикс длины разделяет две части, поэтому перенос байтов из одной части в другую даёт
     * другой хеш.
     *
     * @param encodedResource ресурс в кодировке производителя
     * @param schemaUrl URL схемы ресурса; {@code ""}, если его нет
     */
    public static ResourceHash of(byte[] encodedResource, String schemaUrl) {
        MessageDigest sha256 = sha256();
        sha256.update(ByteBuffer.allocate(Integer.BYTES)
                .putInt(encodedResource.length)
                .array());
        sha256.update(encodedResource);
        sha256.update(schemaUrl.getBytes(StandardCharsets.UTF_8));
        return new ResourceHash(ByteBuffer.wrap(sha256.digest()).getLong());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java runtime provides SHA-256", e);
        }
    }
}
