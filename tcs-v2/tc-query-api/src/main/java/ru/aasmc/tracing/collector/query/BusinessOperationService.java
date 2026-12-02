package ru.aasmc.tracing.collector.query;

import java.util.List;
import ru.aasmc.tracing.collector.domain.operation.KeyValue;
import ru.aasmc.tracing.collector.domain.trace.TraceId;

/**
 * Прикладной API бизнес-операций: трейсы одной операции связываются общими значениями ключей корреляции при
 * чтении, ничего не сохраняя, поэтому порядок прихода трейсов не важен.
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
     * Операция {@code definition}, которой принадлежит значение {@code start}.
     *
     * <p>Обход идёт в ширину по общим значениям ключей определения: найденные трейсы дают новые значения, те —
     * новые трейсы, и так до неподвижной точки. Следуются только ключи определения, поэтому операции разных
     * видов не смешиваются. Обход ограничен {@code tcs.business-operations.max-traces} и
     * {@code max-rounds}: при достижении лимита возвращается детерминированное подмножество с
     * {@code truncated = true}. Если значения нет ни на одном сохранённом трейсе, операция возвращается с
     * пустым списком трейсов — это не ошибка.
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
     * Операции, которым принадлежит трейс: по одной на каждое настроенное определение, обход от которого нашёл
     * хотя бы одно значение ключа; определения, для которых трейс ничего не дал, пропускаются. Список
     * упорядочен по имени определения, чтобы ответ был детерминированным.
     *
     * @param traceId трейс
     * @return операции трейса; пусто, если трейс не участвует ни в одной настроенной операции
     * @throws QueryTimeoutException если обход не уложился в таймаут оператора
     */
    List<BusinessOperationView> operationsOf(TraceId traceId);
}
