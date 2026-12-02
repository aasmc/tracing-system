package ru.aasmc.tracing.collector.persistence;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Одна строка индекса атрибутов трейсов: одно поисковое значение атрибута одного спана в канонической текстовой
 * форме, чтобы трейсы можно было находить по значению атрибута.
 *
 * @param receivedAt метка записи Kafka, принёсшей спан; определяет партицию
 * @param startTime время начала спана, хранится для упорядочения и фильтров по времени
 * @param spanId спан, несущий атрибут
 * @param traceId трейс, которому принадлежит спан
 * @param key ключ атрибута
 * @param value значение атрибута в канонической текстовой форме
 */
public record AttributeRow(Instant receivedAt, Instant startTime, long spanId, UUID traceId, String key, String value) {

    public AttributeRow {
        Objects.requireNonNull(receivedAt, "receivedAt");
        Objects.requireNonNull(startTime, "startTime");
        Objects.requireNonNull(traceId, "traceId");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
    }
}
