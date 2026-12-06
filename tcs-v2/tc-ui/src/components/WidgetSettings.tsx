import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { useApi } from '../api/client';
import type {
  AnalyticsWidgetCreateRequest,
  AnalyticsWidgetResponse,
  ApiAttributeCriterion,
} from '../api/client';
import { CriteriaEditor } from './CriteriaEditor';
import { ErrorNotice, LoadingState } from './ErrorNotice';
import { SettingsMutationError } from './SettingsMutationError';

type MetricType = NonNullable<AnalyticsWidgetResponse['metricType']>;

function WidgetForm({ widget, attributeKeys, definitions, onSaved, onReload, onCancel }: {
  widget?: AnalyticsWidgetResponse;
  attributeKeys: string[];
  definitions: string[];
  onSaved: () => void;
  onReload: () => Promise<void>;
  onCancel: () => void;
}) {
  const api = useApi();
  const [name, setName] = useState(widget?.name ?? '');
  const [metricType, setMetricType] = useState<MetricType>(widget?.metricType ?? 'TRACES');
  const [definitionName, setDefinitionName] = useState(widget?.definitionName ?? '');
  const [groupByKey, setGroupByKey] = useState(widget?.groupByKey ?? '');
  const [position, setPosition] = useState(widget?.position ?? 0);
  const [enabled, setEnabled] = useState(widget?.enabled ?? true);
  const [criteria, setCriteria] = useState<ApiAttributeCriterion[]>(widget?.criteria ?? []);
  const [validation, setValidation] = useState<string | null>(null);
  const mutation = useMutation({
    mutationFn: (body: AnalyticsWidgetCreateRequest) => widget?.id
      ? api.updateWidget(widget.id, { ...body, version: widget.version })
      : api.createWidget(body),
    onSuccess: onSaved,
  });

  const submit = () => {
    if (!name.trim()) {
      setValidation('Укажите название виджета');
      return;
    }
    if (!Number.isInteger(position) || position < 0) {
      setValidation('Порядок должен быть неотрицательным целым числом');
      return;
    }
    if (criteria.some((criterion) => !criterion.key?.trim() || !criterion.value?.trim())) {
      setValidation('Заполните ключ и значение каждого критерия');
      return;
    }
    if (criteria.length > 20) {
      setValidation('Допускается не более 20 критериев');
      return;
    }
    setValidation(null);
    mutation.mutate({
      name: name.trim(),
      metricType,
      definitionName: metricType === 'OPERATIONS' ? definitionName || null : null,
      groupByKey: groupByKey.trim() || null,
      position,
      enabled,
      criteria,
    });
  };

  return (
    <form className="settings-form" onSubmit={(event) => { event.preventDefault(); submit(); }} aria-label={widget ? `Редактирование виджета ${widget.name}` : 'Новый виджет аналитики'}>
      <div className="settings-form-grid">
        <div className="field"><label htmlFor="widget-name">Название виджета</label><input id="widget-name" value={name} onChange={(event) => setName(event.target.value)} /></div>
        <div className="field"><label htmlFor="widget-type">Тип метрики</label><select id="widget-type" value={metricType} onChange={(event) => setMetricType(event.target.value as MetricType)}><option value="TRACES">Трейсы</option><option value="OPERATIONS">Операции</option></select></div>
        {metricType === 'OPERATIONS' && (
          <div className="field"><label htmlFor="widget-definition">Определение операции</label><select id="widget-definition" value={definitionName} onChange={(event) => setDefinitionName(event.target.value)}><option value="">Все определения</option>{definitions.map((definition) => <option key={definition} value={definition}>{definition}</option>)}</select></div>
        )}
        <div className="field"><label htmlFor="widget-group">Ключ группировки</label><input id="widget-group" list="widget-group-keys" value={groupByKey} onChange={(event) => setGroupByKey(event.target.value)} placeholder="Без группировки" /><datalist id="widget-group-keys">{attributeKeys.map((key) => <option key={key} value={key} />)}</datalist></div>
        <div className="field"><label htmlFor="widget-position">Порядок</label><input id="widget-position" type="number" min="0" step="1" value={position} onChange={(event) => setPosition(Number(event.target.value))} /></div>
        <label className="checkbox-field"><input type="checkbox" checked={enabled} onChange={(event) => setEnabled(event.target.checked)} /> Виджет включён</label>
      </div>
      <CriteriaEditor criteria={criteria} onChange={setCriteria} attributeKeys={attributeKeys} required={false} />
      {validation && <p className="field-error" role="alert">{validation}</p>}
      {mutation.error && <SettingsMutationError error={mutation.error} onReload={onReload} />}
      <div className="form-actions">
        <button className="button button-primary" type="submit" disabled={mutation.isPending}>{mutation.isPending ? 'Сохраняем…' : widget ? 'Сохранить виджет' : 'Создать виджет'}</button>
        <button className="button button-secondary" type="button" onClick={onCancel}>Отмена</button>
      </div>
    </form>
  );
}

export function WidgetSettings() {
  const api = useApi();
  const queryClient = useQueryClient();
  const widgetsQuery = useQuery({ queryKey: ['settings-widgets'], queryFn: () => api.widgets() });
  const keysQuery = useQuery({ queryKey: ['attribute-keys'], queryFn: () => api.attributeKeys() });
  const definitionsQuery = useQuery({ queryKey: ['operation-definitions'], queryFn: () => api.definitions() });
  const [creating, setCreating] = useState(false);
  const [editingId, setEditingId] = useState<string | null>(null);
  const [deletingId, setDeletingId] = useState<string | null>(null);

  const refresh = async () => {
    await Promise.all([
      queryClient.invalidateQueries({ queryKey: ['settings-widgets'] }),
      queryClient.invalidateQueries({ queryKey: ['analytics-widgets'] }),
      queryClient.invalidateQueries({ queryKey: ['analytics'] }),
    ]);
  };
  const reload = async () => {
    await widgetsQuery.refetch();
    setCreating(false);
    setEditingId(null);
    setDeletingId(null);
  };
  const deleteMutation = useMutation({
    mutationFn: (widget: AnalyticsWidgetResponse) => api.deleteWidget(widget.id!, widget.version!),
    onSuccess: async () => {
      setDeletingId(null);
      await refresh();
    },
  });
  const saved = async () => {
    await refresh();
    setCreating(false);
    setEditingId(null);
  };
  const editing = widgetsQuery.data?.find((widget) => widget.id === editingId);
  const attributeKeys = keysQuery.data ?? [];
  const definitions = definitionsQuery.data?.map((definition) => definition.name!).filter(Boolean) ?? [];

  return (
    <section className="panel" aria-labelledby="widget-settings-title">
      <div className="section-heading">
        <div><p className="eyebrow">Дашборд</p><h2 id="widget-settings-title">Виджеты аналитики</h2></div>
        <button className="button button-primary" type="button" onClick={() => { setCreating(true); setEditingId(null); }}>Новый виджет</button>
      </div>
      {widgetsQuery.isPending && <LoadingState>Загружаем виджеты…</LoadingState>}
      {widgetsQuery.error && <ErrorNotice error={widgetsQuery.error} title="Не удалось загрузить виджеты" />}
      {keysQuery.error && <ErrorNotice error={keysQuery.error} title="Не удалось загрузить ключи" />}
      {definitionsQuery.error && <ErrorNotice error={definitionsQuery.error} title="Не удалось загрузить определения" />}
      {widgetsQuery.data?.length === 0 && <div className="empty-state">Виджеты не настроены. Создайте первый.</div>}
      {creating && <WidgetForm attributeKeys={attributeKeys} definitions={definitions} onSaved={() => void saved()} onReload={reload} onCancel={() => setCreating(false)} />}
      <div className="settings-list">
        {widgetsQuery.data?.map((widget) => (
          <article className="settings-item" key={widget.id}>
            <div className="settings-item-summary">
              <div><h3>{widget.name}</h3><p>{widget.metricType === 'OPERATIONS' ? 'Операции' : 'Трейсы'} · порядок {widget.position} · версия {widget.version}</p><p className="technical">{widget.criteria?.map((criterion) => `${criterion.key}=${criterion.value}`).join(' AND ') || 'Без критериев'}{widget.groupByKey ? ` · group by ${widget.groupByKey}` : ''}</p></div>
              <span className={widget.enabled ? 'badge badge-success' : 'badge'}>{widget.enabled ? 'Включён' : 'Отключён'}</span>
            </div>
            <div className="form-actions">
              <button className="button button-secondary" type="button" onClick={() => { setEditingId(widget.id!); setCreating(false); }}>Изменить виджет {widget.name}</button>
              <button className="button button-danger" type="button" onClick={() => setDeletingId(widget.id!)}>Удалить виджет {widget.name}</button>
            </div>
            {editing?.id === widget.id && <WidgetForm key={widget.id} widget={editing} attributeKeys={attributeKeys} definitions={definitions} onSaved={() => void saved()} onReload={reload} onCancel={() => setEditingId(null)} />}
            {deletingId === widget.id && (
              <div className="notice notice-warning" role="alert">
                <p>Удалить виджет «{widget.name}»? Это действие нельзя отменить.</p>
                <div className="form-actions">
                  <button className="button button-danger" type="button" disabled={deleteMutation.isPending} onClick={() => deleteMutation.mutate(widget)}>Подтвердить удаление {widget.name}</button>
                  <button className="button button-secondary" type="button" onClick={() => setDeletingId(null)}>Отмена</button>
                </div>
              </div>
            )}
          </article>
        ))}
      </div>
      {deleteMutation.error && <SettingsMutationError error={deleteMutation.error} onReload={reload} />}
    </section>
  );
}
