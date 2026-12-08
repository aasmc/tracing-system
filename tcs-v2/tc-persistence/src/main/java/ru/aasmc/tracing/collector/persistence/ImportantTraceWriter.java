package ru.aasmc.tracing.collector.persistence;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;

/**
 * Запись и обслуживание долговременного хранилища важных трейсов. Все операции идемпотентны: естественные
 * ключи делают повтор пакета или backfill безопасным. Реализация выбирает собственный механизм согласованности;
 * OpenSearch использует deterministic copies, realtime registry и CAS вместо транзакции PostgreSQL.
 */
public interface ImportantTraceWriter {

    /**
     * Уже важные и ещё не истёкшие трейсы среди переданных с их сохранённым первым временем приёма. Такой
     * трейс остаётся важным и после отключения или удаления его правила: поздние спаны копируются до
     * назначенного срока. Сохранённое первое время — единственный надёжный источник для срока нового
     * совпадения: ordinary-строки ранних спанов могли уже удалиться часовым retention.
     *
     * @param traceIds идентификаторы трейсов текущего пакета
     * @param now текущее время по часам приложения
     * @return по каждому живому трейсу его сохранённое {@code first_received_at}
     */
    Map<UUID, Instant> findUnexpiredTraceFirstReceived(Collection<UUID> traceIds, Instant now);

    /**
     * Регистрирует трейсы и копирует их полные спаны, атрибуты и ресурсы из обычных таблиц в долговременные.
     * Копируются только живые обычные строки: то, что уже удалено часовым retention, не восстанавливается.
     *
     * @param traces трейсы для копирования; пустой список допустим
     * @param now текущее время по часам приложения (метка совпадения и обновления реестра)
     * @return число обработанных трейсов и вставленных спанов
     */
    ImportantCopyResult copyImportant(List<ImportantTraceCopy> traces, Instant now);

    /**
     * Копирует важные трейсы с явным текущим пакетом. OpenSearch использует исходные строки пакета, потому что его
     * обычный search ещё может не видеть только что принятые документы. JDBC по умолчанию сохраняет прежнее чтение
     * обычных таблиц в транзакции вызывающего.
     *
     * @param batch текущий ordinary пакет, уже переданный ordinary writer
     * @param traces трейсы для копирования
     * @param now текущее время совпадения и обновления реестра
     * @return число обработанных трейсов и новых important spans
     */
    default ImportantCopyResult copyImportant(IngestBatch batch, List<ImportantTraceCopy> traces, Instant now) {
        return copyImportant(traces, now);
    }

    /**
     * Кандидаты backfill для одного правила: трейсы, у которых в обычном индексе атрибутов есть все пары
     * критериев ({@code AND}), начиная строго после {@code afterTraceId} по возрастанию идентификатора.
     *
     * @param criteria пары ключ/значение правила, от одной до двадцати
     * @param afterTraceId курсор keyset-пагинации; первая страница — с нулевого UUID
     * @param limit наибольшее число трейсов на страницу
     * @return страница идентификаторов трейсов-кандидатов
     */
    List<UUID> findMatchingTraceIds(List<KeyValue> criteria, UUID afterTraceId, int limit);

    /**
     * Статистика трейсов по живым обычным спанам: первое и последнее время приёма и признак ошибки.
     * Трейсы без живых спанов в результат не попадают.
     *
     * @param traceIds идентификаторы трейсов
     * @return по каждому найденному трейсу его статистика
     */
    Map<UUID, TraceStats> findTraceStats(Collection<UUID> traceIds);

    /**
     * Статистика с учётом текущего пакета, который ещё может отсутствовать в обычном search. Реализация по умолчанию
     * использует прежний источник; OpenSearch объединяет найденные ordinary spans со spans текущего batch.
     *
     * @param batch текущий ordinary пакет
     * @param traceIds идентификаторы нужных трейсов
     * @return статистика только трейсов, для которых найден хотя бы один спан
     */
    default Map<UUID, TraceStats> findTraceStats(IngestBatch batch, Collection<UUID> traceIds) {
        return findTraceStats(traceIds);
    }

    /**
     * Удаляет истёкшие трейсы ограниченной страницей вместе с их спанами, атрибутами и совпадениями.
     *
     * @param now текущее время; удаляются трейсы с {@code expires_at <= now}
     * @param limit наибольшее число трейсов за вызов
     * @return число удалённых трейсов
     */
    int deleteExpired(Instant now, int limit);

    /**
     * Удаляет копии ресурсов, на которые не ссылается ни один важный спан, пакетом.
     *
     * @param limit наибольшее число ресурсов за вызов
     * @return число удалённых ресурсов
     */
    int deleteOrphanedResources(int limit);

    /**
     * Статистика трейса по живым обычным спанам.
     *
     * @param firstReceivedAt самое раннее время приёма
     * @param lastReceivedAt самое позднее время приёма
     * @param hasErrors есть ли спан со статусом ERROR
     */
    record TraceStats(Instant firstReceivedAt, Instant lastReceivedAt, boolean hasErrors) {}
}
