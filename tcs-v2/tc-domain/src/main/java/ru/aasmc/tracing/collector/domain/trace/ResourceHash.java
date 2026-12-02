package ru.aasmc.tracing.collector.domain.trace;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Identifies a resource by its content, so each distinct resource is stored once and spans refer to it by this value.
 *
 * @param value the first 8 bytes of the SHA-256 digest as a signed long
 */
public record ResourceHash(long value) {

    /**
     * The hash of a resource: SHA-256 over the length of {@code encodedResource} (4 bytes, big-endian), the bytes
     * themselves and the UTF-8 bytes of {@code schemaUrl}. The length prefix keeps the two parts apart, so moving
     * bytes from one part to the other gives a different hash.
     *
     * @param encodedResource the resource as the producer encoded it
     * @param schemaUrl the schema URL of the resource; {@code ""} when there is none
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
