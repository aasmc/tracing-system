package ru.aasmc.tracing.collector.opensearch.codec;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import ru.aasmc.tracing.collector.domain.trace.ResourceHash;
import ru.aasmc.tracing.collector.domain.trace.SpanId;
import ru.aasmc.tracing.collector.domain.trace.TraceId;
import ru.aasmc.tracing.collector.persistence.AttributeRow;
import ru.aasmc.tracing.collector.persistence.ResourceRow;
import ru.aasmc.tracing.collector.persistence.SpanRow;

/**
 * Строит детерминированные natural IDs обычных документов и преобразует идентификаторы без потери знакового бита.
 * Trace ID хранится как 32 lowercase hex-символа, span/resource ID — как 16. Такая форма сохраняет unsigned
 * лексикографический порядок и не зависит от того, отрицателен ли исходный signed long.
 */
public final class DocumentIds {

    private DocumentIds() {}

    /**
     * Формирует natural ID спана: {@code traceId:spanId:receivedAtEpochMillis}. Метка Kafka попадает в ID именно
     * в миллисекундах, а не в наносекундах, поэтому повтор той же логической записи детерминирован.
     *
     * @param row исходная строка спана
     * @return ID длиной не более 512 байт в UTF-8
     */
    public static String span(SpanRow row) {
        return traceId(row.traceId())
                + ':'
                + spanId(row.spanId())
                + ':'
                + row.receivedAt().toEpochMilli();
    }

    /**
     * Формирует SHA-256 от естественного ключа атрибута
     * {@code traceId|spanId|key|value|receivedAtEpochMillis}. Дайджест всегда занимает 64 байта в hex, что значительно
     * меньше 512-байтового ограничения OpenSearch даже при неограниченной длине исходных key/value.
     *
     * @param row исходная строка атрибута
     * @return 64 lowercase hex-символа SHA-256
     */
    public static String attribute(AttributeRow row) {
        String naturalKey = traceId(row.traceId())
                + '|'
                + spanId(row.spanId())
                + '|'
                + row.key()
                + '|'
                + row.value()
                + '|'
                + row.receivedAt().toEpochMilli();
        return sha256(naturalKey);
    }

    /**
     * Формирует ID ресурса внутри временного bucket. Одинаковый resource hash допустим в разных buckets и не
     * смешивает их сроки хранения.
     *
     * @param row исходная строка ресурса
     * @return 16 lowercase hex-символов unsigned resource hash
     */
    public static String resource(ResourceRow row) {
        return resourceHash(row.hash());
    }

    /** Возвращает deterministic ID important span без receivedAt: у копии один natural key на весь срок registry. */
    public static String importantSpan(SpanRow row) {
        return traceId(row.traceId()) + ':' + spanId(row.spanId());
    }

    /** Возвращает SHA-256 natural key important attribute без receivedAt, как у текущего долговременного хранилища. */
    public static String importantAttribute(AttributeRow row) {
        return sha256(traceId(row.traceId()) + '|' + spanId(row.spanId()) + '|' + row.key() + '|' + row.value());
    }

    /** Возвращает ID resource, изолированного trace ID: один hash может встречаться у разных важных трейсов. */
    public static String importantResource(UUID traceId, long resourceHash) {
        return traceId(traceId) + ':' + resourceHash(resourceHash);
    }

    /**
     * Преобразует UUID в фиксированную lowercase hex-форму без дефисов.
     *
     * @param traceId идентификатор трейса
     * @return 32 hex-символа
     */
    public static String traceId(UUID traceId) {
        return TraceId.fromUuid(traceId).toHex();
    }

    /**
     * Восстанавливает доменный trace ID из canonical hex.
     *
     * @param hex 32 hex-символа
     * @return доменный trace ID с теми же 128 битами
     */
    public static TraceId traceId(String hex) {
        return TraceId.parse(hex);
    }

    /**
     * Преобразует signed span ID в unsigned hex без изменения битового представления.
     *
     * @param spanId 64-битный span ID, возможно отрицательный
     * @return 16 lowercase hex-символов
     */
    public static String spanId(long spanId) {
        return HexFormat.of().toHexDigits(spanId);
    }

    /**
     * Восстанавливает доменный span ID из canonical hex, включая отрицательное signed-значение.
     *
     * @param hex 16 hex-символов
     * @return доменный span ID с исходными 64 битами
     */
    public static SpanId spanId(String hex) {
        return SpanId.parse(hex);
    }

    /**
     * Преобразует resource hash в unsigned hex без потери старшего бита.
     *
     * @param resourceHash 64-битный resource hash, возможно отрицательный
     * @return 16 lowercase hex-символов
     */
    public static String resourceHash(long resourceHash) {
        return HexFormat.of().toHexDigits(resourceHash);
    }

    /**
     * Восстанавливает доменный resource hash из canonical hex.
     *
     * @param hex 16 hex-символов
     * @return resource hash с исходными 64 битами
     */
    public static ResourceHash resourceHash(String hex) {
        return new ResourceHash(HexFormat.fromHexDigitsToLong(hex));
    }

    /**
     * Считает SHA-256 от канонического документного содержимого. Используется codec для content_hash, отделённого
     * от natural ID атрибута: обе функции разделяют один безопасный алгоритм и hex-формат.
     *
     * @param content каноническое содержимое в кодировке UTF-8
     * @return 64 lowercase hex-символа SHA-256
     */
    static String sha256ForCodec(String content) {
        return sha256(content);
    }

    /**
     * Считает дайджест UTF-8 natural key. SHA-256 гарантированно присутствует в Java runtime, поэтому отсутствие
     * алгоритма означает неисправность окружения, а не допустимый вход.
     *
     * @param naturalKey естественный ключ в кодировке UTF-8
     * @return 64 lowercase hex-символа дайджеста
     */
    private static String sha256(String naturalKey) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(naturalKey.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("Every Java runtime provides SHA-256", exception);
        }
    }
}
