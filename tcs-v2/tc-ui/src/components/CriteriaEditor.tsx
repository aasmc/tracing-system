import { useQuery } from '@tanstack/react-query';
import { useId } from 'react';
import { useApi } from '../api/client';
import type { ApiAttributeCriterion } from '../api/client';

function CriterionValueInput({ id, criterion, onChange }: {
  id: string;
  criterion: ApiAttributeCriterion;
  onChange: (value: string) => void;
}) {
  const api = useApi();
  const suggestions = useQuery({
    queryKey: ['attribute-values', criterion.key, criterion.value],
    queryFn: () => api.attributeValues(criterion.key!, criterion.value ?? ''),
    enabled: Boolean(criterion.key),
  });
  return (
    <>
      <input
        id={id}
        list={`${id}-values`}
        value={criterion.value ?? ''}
        onChange={(event) => onChange(event.target.value)}
        placeholder="bookstore"
      />
      <datalist id={`${id}-values`}>
        {suggestions.data?.map((value) => <option value={value} key={value} />)}
      </datalist>
    </>
  );
}

export function CriteriaEditor({ criteria, onChange, attributeKeys, required }: {
  criteria: ApiAttributeCriterion[];
  onChange: (criteria: ApiAttributeCriterion[]) => void;
  attributeKeys: string[];
  required: boolean;
}) {
  const prefix = useId();
  return (
    <fieldset className="criteria-fieldset settings-criteria">
      <legend>Критерии (AND, в заданном порядке)</legend>
      {criteria.length === 0 && (
        <p className="field-hint">{required ? 'Добавьте хотя бы один критерий.' : 'Без критериев учитываются все подходящие данные.'}</p>
      )}
      {criteria.map((criterion, index) => {
        const keyId = `${prefix}-key-${index}`;
        const valueId = `${prefix}-value-${index}`;
        return (
          <div className="criterion-row" key={`${prefix}-${index}`}>
            <div className="field">
              <label htmlFor={keyId}>Ключ критерия {index + 1}</label>
              <input
                id={keyId}
                list={`${prefix}-keys`}
                value={criterion.key ?? ''}
                onChange={(event) => onChange(criteria.map((item, itemIndex) => itemIndex === index ? { ...item, key: event.target.value } : item))}
                placeholder="client_id"
              />
            </div>
            <div className="field criterion-value">
              <label htmlFor={valueId}>Значение критерия {index + 1}</label>
              <CriterionValueInput
                id={valueId}
                criterion={criterion}
                onChange={(value) => onChange(criteria.map((item, itemIndex) => itemIndex === index ? { ...item, value } : item))}
              />
            </div>
            <button
              className="button button-icon"
              type="button"
              aria-label={`Удалить критерий ${index + 1}`}
              onClick={() => onChange(criteria.filter((_, itemIndex) => itemIndex !== index))}
            >
              <span aria-hidden="true">×</span>
            </button>
          </div>
        );
      })}
      <datalist id={`${prefix}-keys`}>
        {attributeKeys.map((key) => <option value={key} key={key} />)}
      </datalist>
      <button className="button button-secondary" type="button" onClick={() => onChange([...criteria, { key: '', value: '' }])}>
        Добавить критерий
      </button>
    </fieldset>
  );
}
