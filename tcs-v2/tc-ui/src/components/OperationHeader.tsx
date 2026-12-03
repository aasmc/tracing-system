import type { BusinessOperationView } from '../api/client';
import { formatInstant, formatNanos } from '../utils/format';

export function OperationHeader({ operation }: { operation: BusinessOperationView }) {
  const duration = operation.start && operation.end
    ? (Date.parse(operation.end) - Date.parse(operation.start)) * 1_000_000
    : 0;
  return (
    <header className="operation-header">
      <div>
        <p className="eyebrow">Бизнес-операция</p>
        <h1>{operation.definition}</h1>
        <div className="tag-list" aria-label="Основные значения">
          {operation.primaryValues?.map((value) => <code className="tag" key={value}>{value}</code>)}
        </div>
      </div>
      <dl className="summary-grid">
        <div><dt>Начало (UTC)</dt><dd>{formatInstant(operation.start)}</dd></div>
        <div><dt>Окончание (UTC)</dt><dd>{formatInstant(operation.end)}</dd></div>
        <div><dt>Общая длительность</dt><dd>{formatNanos(duration)}</dd></div>
        <div><dt>Трейсы</dt><dd>{operation.traces?.length ?? 0}</dd></div>
      </dl>
      {operation.hasErrors && <div className="notice notice-error" role="status">В одном или нескольких трейсах операции есть ошибки.</div>}
      {operation.truncated && (
        <div className="notice notice-warning" role="status">
          Операция обрезана по лимиту трейсов. Проверьте ключи определения: слишком общее значение может связывать независимые операции.
        </div>
      )}
    </header>
  );
}
