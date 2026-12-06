import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { useApi } from '../api/client';
import type { AttributeCriterion, SearchRequest } from '../api/client';
import { toDateTimeLocal, toIsoUtc } from '../utils/format';
import { ErrorNotice } from './ErrorNotice';

interface CriterionRow extends AttributeCriterion {
  id: number;
}

let nextRowId = 1;

export function AttributeCriteriaForm({ onSearch, searching, initialRequest }: {
  onSearch: (request: Omit<SearchRequest, 'cursor'>) => void;
  searching: boolean;
  initialRequest?: Omit<SearchRequest, 'cursor'> | null;
}) {
  const api = useApi();
  const [rows, setRows] = useState<CriterionRow[]>(() => initialRequest?.criteria.length
    ? initialRequest.criteria.map((criterion) => ({ ...criterion, id: nextRowId++ }))
    : [{ id: nextRowId++, key: '', value: '' }]);
  const [from, setFrom] = useState(toDateTimeLocal(initialRequest?.from));
  const [to, setTo] = useState(toDateTimeLocal(initialRequest?.to));
  const [limit, setLimit] = useState(initialRequest?.limit ?? 20);
  const [validation, setValidation] = useState<string | null>(null);
  const keysQuery = useQuery({ queryKey: ['attribute-keys'], queryFn: () => api.attributeKeys() });

  const updateRow = (id: number, patch: Partial<CriterionRow>) => {
    setRows((current) => current.map((row) => row.id === id ? { ...row, ...patch } : row));
  };

  const submit = (event: React.FormEvent) => {
    event.preventDefault();
    if (rows.some((row) => !row.key.trim() || !row.value.trim())) {
      setValidation('Заполните ключ и значение в каждой строке или удалите строку');
      return;
    }
    if (from && to && new Date(from) >= new Date(to)) {
      setValidation('Начало диапазона должно быть раньше конца');
      return;
    }
    setValidation(null);
    onSearch({
      criteria: rows.map(({ key, value }) => ({ key: key.trim(), value: value.trim() })),
      from: toIsoUtc(from),
      to: toIsoUtc(to),
      limit,
    });
  };

  return (
    <section className="panel" aria-labelledby="attribute-search-title">
      <div className="section-heading">
        <div>
          <p className="eyebrow">UC-07 · UC-08</p>
          <h2 id="attribute-search-title">Поиск по атрибутам</h2>
        </div>
        <span className="technical-label">критерии объединяются по AND</span>
      </div>
      <form onSubmit={submit}>
        <fieldset className="criteria-fieldset">
          <legend>Критерии</legend>
          {rows.map((row, index) => (
            <div className="criterion-row" key={row.id}>
              <div className="field">
                <label htmlFor={`criterion-key-${row.id}`}>Ключ атрибута {index + 1}</label>
                <input
                  id={`criterion-key-${row.id}`}
                  list="searchable-attribute-keys"
                  value={row.key}
                  onChange={(event) => updateRow(row.id, { key: event.target.value })}
                  placeholder="user_id"
                  autoComplete="off"
                />
              </div>
              <div className="field criterion-value">
                <label htmlFor={`criterion-value-${row.id}`}>Значение {index + 1}</label>
                <input
                  id={`criterion-value-${row.id}`}
                  value={row.value}
                  onChange={(event) => updateRow(row.id, { value: event.target.value })}
                  placeholder="u-42"
                />
              </div>
              <button
                className="button button-icon"
                type="button"
                aria-label={`Удалить критерий ${index + 1}`}
                onClick={() => setRows((current) => current.filter((item) => item.id !== row.id))}
                disabled={rows.length === 1}
              >
                <span aria-hidden="true">×</span>
              </button>
            </div>
          ))}
          <datalist id="searchable-attribute-keys">
            {keysQuery.data?.map((key) => <option value={key} key={key} />)}
          </datalist>
          {keysQuery.error && <ErrorNotice error={keysQuery.error} title="Не удалось загрузить ключи" />}
          <button
            className="button button-secondary"
            type="button"
            onClick={() => setRows((current) => [...current, { id: nextRowId++, key: '', value: '' }])}
          >
            Добавить критерий
          </button>
        </fieldset>
        <div className="range-grid">
          <div className="field">
            <label htmlFor="search-from">Начало (UTC)</label>
            <input id="search-from" type="datetime-local" step="1" value={from} onChange={(event) => setFrom(event.target.value)} />
          </div>
          <div className="field">
            <label htmlFor="search-to">Конец (UTC)</label>
            <input id="search-to" type="datetime-local" step="1" value={to} onChange={(event) => setTo(event.target.value)} />
          </div>
          <div className="field field-small">
            <label htmlFor="search-limit">На странице</label>
            <input id="search-limit" type="number" min="1" max="100" value={limit} onChange={(event) => setLimit(Number(event.target.value))} />
          </div>
        </div>
        {validation && <p className="field-error" role="alert">{validation}</p>}
        <div className="form-actions">
          <button className="button button-primary" type="submit" disabled={searching}>
            {searching ? 'Ищем…' : 'Найти трейсы'}
          </button>
          <span className="field-hint">Повторный ключ с другим значением добавляет отдельный критерий.</span>
        </div>
      </form>
    </section>
  );
}
