import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { useApi } from '../api/client';
import type { ApiAttributeCriterion, ImportantRuleCreateRequest, ImportantRuleResponse } from '../api/client';
import { parseDuration } from '../utils/format';
import { CriteriaEditor } from './CriteriaEditor';
import { ErrorNotice, LoadingState } from './ErrorNotice';
import { SettingsMutationError } from './SettingsMutationError';

function ImportantRuleForm({ rule, attributeKeys, onSaved, onReload, onCancel }: {
  rule?: ImportantRuleResponse;
  attributeKeys: string[];
  onSaved: () => void;
  onReload: () => Promise<void>;
  onCancel: () => void;
}) {
  const api = useApi();
  const [name, setName] = useState(rule?.name ?? '');
  const [retention, setRetention] = useState(rule?.retention ?? 'P7D');
  const [enabled, setEnabled] = useState(rule?.enabled ?? true);
  const [criteria, setCriteria] = useState<ApiAttributeCriterion[]>(rule?.criteria ?? [{ key: '', value: '' }]);
  const [validation, setValidation] = useState<string | null>(null);
  const mutation = useMutation({
    mutationFn: (body: ImportantRuleCreateRequest) => rule?.id
      ? api.updateImportantRule(rule.id, { ...body, version: rule.version })
      : api.createImportantRule(body),
    onSuccess: onSaved,
  });

  const submit = () => {
    if (!name.trim()) return setValidation('Укажите название правила');
    if (parseDuration(retention) <= 0) return setValidation('Укажите положительный срок хранения ISO-8601, например P7D');
    if (!criteria.length || criteria.some((criterion) => !criterion.key?.trim() || !criterion.value?.trim())) {
      return setValidation('Добавьте хотя бы один полностью заполненный критерий');
    }
    if (criteria.length > 20) return setValidation('Допускается не более 20 критериев');
    setValidation(null);
    mutation.mutate({ name: name.trim(), retention, enabled, criteria });
  };

  return (
    <form className="settings-form" onSubmit={(event) => { event.preventDefault(); submit(); }} aria-label={rule ? `Редактирование правила ${rule.name}` : 'Новое правило важности'}>
      <div className="settings-form-grid">
        <div className="field"><label htmlFor="rule-name">Название правила</label><input id="rule-name" value={name} onChange={(event) => setName(event.target.value)} /></div>
        <div className="field"><label htmlFor="rule-retention">Срок хранения (ISO-8601)</label><input id="rule-retention" value={retention} onChange={(event) => setRetention(event.target.value)} placeholder="P7D" /><p className="field-hint">Например, P1D — один день, P30D — тридцать дней.</p></div>
        <label className="checkbox-field"><input type="checkbox" checked={enabled} onChange={(event) => setEnabled(event.target.checked)} /> Правило включено</label>
      </div>
      <CriteriaEditor criteria={criteria} onChange={setCriteria} attributeKeys={attributeKeys} required />
      {validation && <p className="field-error" role="alert">{validation}</p>}
      {mutation.error && <SettingsMutationError error={mutation.error} onReload={onReload} />}
      <div className="form-actions">
        <button className="button button-primary" type="submit" disabled={mutation.isPending}>{mutation.isPending ? 'Сохраняем…' : rule ? 'Сохранить правило' : 'Создать правило'}</button>
        <button className="button button-secondary" type="button" onClick={onCancel}>Отмена</button>
      </div>
    </form>
  );
}

export function ImportantRuleSettings() {
  const api = useApi();
  const queryClient = useQueryClient();
  const rulesQuery = useQuery({ queryKey: ['important-rules'], queryFn: () => api.importantRules() });
  const keysQuery = useQuery({ queryKey: ['attribute-keys'], queryFn: () => api.attributeKeys() });
  const [creating, setCreating] = useState(false);
  const [editingId, setEditingId] = useState<string | null>(null);
  const [deletingId, setDeletingId] = useState<string | null>(null);

  const reload = async () => {
    await rulesQuery.refetch();
    setCreating(false);
    setEditingId(null);
    setDeletingId(null);
  };
  const saved = async () => {
    await queryClient.invalidateQueries({ queryKey: ['important-rules'] });
    setCreating(false);
    setEditingId(null);
  };
  const deleteMutation = useMutation({
    mutationFn: (rule: ImportantRuleResponse) => api.deleteImportantRule(rule.id!, rule.version!),
    onSuccess: async () => {
      setDeletingId(null);
      await queryClient.invalidateQueries({ queryKey: ['important-rules'] });
    },
  });
  const editing = rulesQuery.data?.find((rule) => rule.id === editingId);
  const keys = keysQuery.data ?? [];

  return (
    <section className="panel" aria-labelledby="important-settings-title">
      <div className="section-heading">
        <div><p className="eyebrow">Длительное хранение</p><h2 id="important-settings-title">Правила важности</h2></div>
        <button className="button button-primary" type="button" onClick={() => { setCreating(true); setEditingId(null); }}>Новое правило</button>
      </div>
      <p className="field-hint">Правила применяются к новым данным и к подходящим трейсам в ещё доступном обычном часовом окне. При нескольких совпадениях выбирается наибольший срок.</p>
      {rulesQuery.isPending && <LoadingState>Загружаем правила…</LoadingState>}
      {rulesQuery.error && <ErrorNotice error={rulesQuery.error} title="Не удалось загрузить правила" />}
      {keysQuery.error && <ErrorNotice error={keysQuery.error} title="Не удалось загрузить ключи" />}
      {rulesQuery.data?.length === 0 && <div className="empty-state">Правила не настроены. Создайте первое.</div>}
      {creating && <ImportantRuleForm attributeKeys={keys} onSaved={() => void saved()} onReload={reload} onCancel={() => setCreating(false)} />}
      <div className="settings-list">
        {rulesQuery.data?.map((rule) => (
          <article className="settings-item" key={rule.id}>
            <div className="settings-item-summary">
              <div><h3>{rule.name}</h3><p>Хранение <code>{rule.retention}</code> · версия {rule.version}</p><p className="technical">{rule.criteria?.map((criterion) => `${criterion.key}=${criterion.value}`).join(' AND ')}</p></div>
              <span className={rule.enabled ? 'badge badge-success' : 'badge'}>{rule.enabled ? 'Включено' : 'Отключено'}</span>
            </div>
            <div className="form-actions">
              <button className="button button-secondary" type="button" onClick={() => { setEditingId(rule.id!); setCreating(false); }}>Изменить правило {rule.name}</button>
              <button className="button button-danger" type="button" onClick={() => setDeletingId(rule.id!)}>Удалить правило {rule.name}</button>
            </div>
            {editing?.id === rule.id && <ImportantRuleForm key={rule.id} rule={editing} attributeKeys={keys} onSaved={() => void saved()} onReload={reload} onCancel={() => setEditingId(null)} />}
            {deletingId === rule.id && (
              <div className="notice notice-warning" role="alert">
                <p>Удалить правило «{rule.name}»? Уже сохранённые важные трейсы останутся до назначенного им срока.</p>
                <div className="form-actions">
                  <button className="button button-danger" type="button" disabled={deleteMutation.isPending} onClick={() => deleteMutation.mutate(rule)}>Подтвердить удаление {rule.name}</button>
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
