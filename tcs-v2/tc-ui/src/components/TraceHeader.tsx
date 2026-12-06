import type { TraceView } from '../api/client';
import { formatInstant, formatNanos, parseDuration } from '../utils/format';

export function TraceHeader({ trace }: { trace: TraceView }) {
  const summary = trace.summary;
  return (
    <header className="trace-header">
      <div>
        <p className="eyebrow">Трейс</p>
        <h1>{summary?.rootSpanName ?? 'Частичный трейс'}</h1>
        <code className="trace-id">{trace.traceId}</code>
      </div>
      <dl className="summary-grid">
        <div><dt>Начало (UTC)</dt><dd>{formatInstant(summary?.start)}</dd></div>
        <div><dt>Длительность</dt><dd>{formatNanos(parseDuration(summary?.duration))}</dd></div>
        <div><dt>Спаны</dt><dd>{summary?.spanCount ?? trace.spans?.length ?? 0}</dd></div>
        <div><dt>Ошибки</dt><dd className={summary?.errorCount ? 'error-text' : undefined}>{summary?.errorCount ?? 0}</dd></div>
      </dl>
      {!summary?.rootSpanFound && (
        <div className="notice notice-warning" role="status">Корневой спан ещё не получен или уже удалён. Показан частичный трейс.</div>
      )}
      {trace.truncated && (
        <div className="notice notice-warning" role="status">Трейс обрезан по лимиту числа спанов. Показаны самые ранние фрагменты.</div>
      )}
      {summary?.important && (
        <div className="notice important-metadata" role="status">
          <span className="badge badge-important">Важный</span>
          {summary.matchedRules?.map((rule) => <span className="tag" key={rule.ruleId}>{rule.ruleName}</span>)}
          <span>Хранится до: {formatInstant(summary.expiresAt)}</span>
        </div>
      )}
      <div className="service-list" aria-label="Сервисы трейса">
        {summary?.serviceNames?.map((service) => <span className="tag" key={service}>{service}</span>)}
      </div>
    </header>
  );
}
