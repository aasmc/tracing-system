import { Link } from 'react-router-dom';
import type { BusinessOperationView } from '../api/client';

export function BusinessOperationChips({ operations }: { operations: BusinessOperationView[] }) {
  if (!operations.length) return null;
  return (
    <section className="operations-strip" aria-labelledby="trace-operations-title">
      <h2 id="trace-operations-title">Бизнес-операции</h2>
      <div className="chip-list">
        {operations.map((operation) => {
          const primary = operation.primaryValues?.[0];
          const linkingValue = operation.traces
            ?.flatMap((trace) => trace.linkingValues ?? [])
            .find((item) => item.value === primary);
          if (!operation.definition || !primary || !linkingValue?.key) return null;
          const query = new URLSearchParams({ key: linkingValue.key, value: primary });
          return (
            <Link
              className="operation-chip"
              to={`/operations/${encodeURIComponent(operation.definition)}?${query}`}
              key={operation.definition}
            >
              <strong>{operation.definition}</strong>
              <span>{primary} · {operation.traces?.length ?? 0} трейсов</span>
              {operation.important && <span className="badge badge-important">Важный</span>}
              {operation.hasErrors && <span className="error-dot" title="Есть ошибки" aria-label="Есть ошибки" />}
            </Link>
          );
        })}
      </div>
    </section>
  );
}
