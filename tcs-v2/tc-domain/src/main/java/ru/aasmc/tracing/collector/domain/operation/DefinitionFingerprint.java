package ru.aasmc.tracing.collector.domain.operation;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** SHA-256 полного определения операции: имени, описания и упорядоченных ключей с длинами каждого значения. */
public final class DefinitionFingerprint {

    private DefinitionFingerprint() {}

    public static String of(BusinessOperationDefinition definition) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            update(digest, definition.name());
            update(digest, definition.description());
            digest.update(ByteBuffer.allocate(4).putInt(definition.keys().size()));
            definition.keys().forEach(key -> update(digest, key));
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static void update(MessageDigest digest, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        digest.update(ByteBuffer.allocate(4).putInt(bytes.length));
        digest.update(bytes);
    }
}
