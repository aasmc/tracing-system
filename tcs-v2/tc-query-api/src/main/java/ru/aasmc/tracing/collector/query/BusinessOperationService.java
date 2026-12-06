package ru.aasmc.tracing.collector.query;

import java.util.List;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/**
 * Прикладной API бизнес-операций читает сохранённую проекцию. Порядок прихода трейсов не важен: поздние связи
 * сливаются фоновым projector, а ответ содержит dataAsOf и признак partial для недоступных expired members.
 */
public interface BusinessOperationService {

    /**
     * Все настроенные определения операций. Каждый ключ помечен {@code seenInWindow}: {@code false} означает,
     * что ключ не встречался в индексе атрибутов за окно хранения, — обычно это рассогласованная настройка
     * (продюсер не помечает ключ как поисковый), и обход такой ключ преследовать не сможет.
     *
     * @return определения, по одному на настроенный вид операции; пусто, если операции не настроены
     * @throws QueryTimeoutException если чтение ключей не уложилось в таймаут оператора
     */
    List<BusinessOperationDefinitionView> definitions();

    /**
     * Операция {@code definition} читается из сохранённой проекции по значению {@code start}. Пустой результат
     * означает отсутствие проекции или доступных members и не является ошибкой. Ответ содержит dataAsOf и partial.
     *
     * @param definition имя настроенного определения
     * @param start значение одного из ключей определения, например идентификатор сессии входа
     * @return операция с трейсами, обзорами и связывающими значениями
     * @throws QueryViolationException {@code UNKNOWN_DEFINITION}, если определение с таким именем не настроено
     * @throws ru.aasmc.tracing.collector.domain.DomainViolationException {@code KEY_NOT_IN_DEFINITION}, если
     *     ключ стартового значения не входит в ключи определения
     * @throws QueryTimeoutException если обход не уложился в таймаут оператора
     */
    BusinessOperationView operation(String definition, KeyValue start);

    /**
     * Операции трейса читаются из проекции, по одной на определение; полностью недоступные результаты пропускаются.
     * Список упорядочен по имени определения, чтобы ответ был детерминированным.
     *
     * @param traceId трейс
     * @return операции трейса; пусто, если трейс не участвует ни в одной настроенной операции
     * @throws QueryTimeoutException если обход не уложился в таймаут оператора
     */
    List<BusinessOperationView> operationsOf(TraceId traceId);
}
