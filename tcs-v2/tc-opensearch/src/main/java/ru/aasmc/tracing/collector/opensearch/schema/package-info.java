/**
 * Версионированная схема OpenSearch и её идемпотентная начальная инициализация. Пакет отделяет ownership
 * administrative resources от клиентского transport: JSON templates задают mappings/settings, IndexNames задаёт
 * канонические имена, а provisioner только создаёт отсутствующие ресурсы и проверяет существующие.
 *
 * <p>Обычные span/attribute/resource данные разбиваются на конкретные временные buckets для последующего удаления
 * истёкших индексов целиком. Такое разбиение не является sharding: shards и routing настраиваются независимо.
 * Phase 1 создаёт current/next buckets и постоянные индексы; future coverage и retention cleanup относятся к
 * maintenance в Phase 2. Переход к новой версии схемы создаёт новые ресурсы вместо мутации старых данных.
 */
package ru.aasmc.tracing.collector.opensearch.schema;
