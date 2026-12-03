import { useQuery } from '@tanstack/react-query';
import { useEffect, useMemo, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { useApi } from '../api/client';
import { ErrorNotice, LoadingState } from './ErrorNotice';

export function OperationSearchForm({ initialDefinition }: { initialDefinition?: string }) {
  const api = useApi();
  const navigate = useNavigate();
  const [definition, setDefinition] = useState(initialDefinition ?? '');
  const [key, setKey] = useState('');
  const [value, setValue] = useState('');
  const [validation, setValidation] = useState<string | null>(null);
  const definitionsQuery = useQuery({ queryKey: ['operation-definitions'], queryFn: () => api.definitions() });

  useEffect(() => {
    if (!definition && definitionsQuery.data?.length) setDefinition(definitionsQuery.data[0].name ?? '');
  }, [definition, definitionsQuery.data]);

  useEffect(() => setKey(''), [definition]);

  const selected = useMemo(
    () => definitionsQuery.data?.find((item) => item.name === definition),
    [definition, definitionsQuery.data],
  );

  const submit = (event: React.FormEvent) => {
    event.preventDefault();
    if (!definition || !key || !value.trim()) {
      setValidation('Выберите определение, ключ и укажите значение');
      return;
    }
    const query = new URLSearchParams({ key, value: value.trim() });
    void navigate(`/operations/${encodeURIComponent(definition)}?${query}`);
  };

  return (
    <section className="panel" aria-labelledby="operation-search-title">
      <div className="section-heading">
        <div>
          <p className="eyebrow">UC-09</p>
          <h2 id="operation-search-title">Бизнес-операция</h2>
        </div>
        <span className="technical-label">обход связей по ключам определения</span>
      </div>
      {definitionsQuery.isPending && <LoadingState>Загружаем определения…</LoadingState>}
      {definitionsQuery.error && <ErrorNotice error={definitionsQuery.error} title="Не удалось загрузить определения" />}
      {definitionsQuery.data && (
        <form onSubmit={submit} className="operation-search-grid">
          <div className="field">
            <label htmlFor="operation-definition">Определение</label>
            <select
              id="operation-definition"
              value={definition}
              onChange={(event) => setDefinition(event.target.value)}
              disabled={Boolean(initialDefinition)}
            >
              {!definition && <option value="">Выберите…</option>}
              {definitionsQuery.data.map((item) => <option value={item.name} key={item.name}>{item.name}</option>)}
            </select>
            {selected?.description && <p className="field-hint">{selected.description}</p>}
          </div>
          <div className="field">
            <label htmlFor="operation-key">Связывающий ключ</label>
            <select id="operation-key" value={key} onChange={(event) => setKey(event.target.value)}>
              <option value="">Выберите…</option>
              {selected?.keys?.map((item) => (
                <option value={item.key} key={item.key}>
                  {item.key}{item.seenInWindow ? '' : ' (не встречался в окне)'}
                </option>
              ))}
            </select>
          </div>
          <div className="field">
            <label htmlFor="operation-value">Значение</label>
            <input id="operation-value" value={value} onChange={(event) => setValue(event.target.value)} placeholder="as-777" />
          </div>
          <button className="button button-primary operation-submit" type="submit">Показать операцию</button>
          {validation && <p className="field-error form-wide" role="alert">{validation}</p>}
        </form>
      )}
    </section>
  );
}
