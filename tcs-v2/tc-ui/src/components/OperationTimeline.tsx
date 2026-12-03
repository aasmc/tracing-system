import { Link } from 'react-router-dom';
import type { BusinessOperationView } from '../api/client';
import { formatInstant, formatNanos, parseDuration } from '../utils/format';

export function OperationTimeline({ operation }: { operation: BusinessOperationView }) {
  const traces = [...(operation.traces ?? [])].sort(
    (a, b) => Date.parse(a.summary?.start ?? '') - Date.parse(b.summary?.start ?? ''),
  );
  const fallbackStart = Math.min(...traces.map((trace) => Date.parse(trace.summary?.start ?? '')));
  const start = Date.parse(operation.start ?? '') || fallbackStart;
  const fallbackEnd = Math.max(...traces.map((trace) =>
    Date.parse(trace.summary?.start ?? '') + parseDuration(trace.summary?.duration) / 1_000_000,
  ));
  const end = Date.parse(operation.end ?? '') || fallbackEnd;
  const width = Math.max(end - start, 1);

  return (
    <section className="panel timeline-panel" aria-labelledby="operation-timeline-title">
      <div className="section-heading">
        <div>
          <p className="eyebrow">Общая временная ось</p>
          <h2 id="operation-timeline-title">Ход операции</h2>
        </div>
        <span className="technical-label">{formatNanos(width * 1_000_000)}</span>
      </div>
      {!traces.length ? (
        <div className="empty-state">
          <strong>Трейсы не найдены</strong>
          <p>Значение ещё не проиндексировано или уже вышло из окна хранения.</p>
        </div>
      ) : (
        <>
          <div className="timeline-axis" aria-hidden="true">
            {[0, 0.25, 0.5, 0.75, 1].map((fraction) => (
              <span key={fraction} style={{ left: `${fraction * 100}%` }}>
                {formatInstant(new Date(start + width * fraction).toISOString())}
              </span>
            ))}
          </div>
          <div className="timeline-rows">
            {traces.map((trace, index) => {
              const summary = trace.summary;
              const traceStart = Date.parse(summary?.start ?? '');
              const left = Math.max(0, (traceStart - start) / width * 100);
              const durationMs = parseDuration(summary?.duration) / 1_000_000;
              const barWidth = Math.min(Math.max(durationMs / width * 100, 0.8), 100 - left);
              return (
                <article className="timeline-row" key={summary?.traceId ?? index}>
                  <div className="timeline-trace-info">
                    <Link to={`/traces/${summary?.traceId}`}>
                      <strong>{summary?.rootSpanName ?? 'Трейс'}</strong>
                      <code>{summary?.traceId}</code>
                    </Link>
                    <span>{summary?.rootServiceName} · {summary?.spanCount ?? 0} спанов</span>
                    <div className="tag-list">
                      {trace.linkingValues?.map((item) => (
                        <Link
                          className="tag linking-tag"
                          key={`${item.key}-${item.value}-${item.spanId}`}
                          to={`/traces/${summary?.traceId}?span=${item.spanId}`}
                          title={`${item.key}=${item.value}`}
                        >
                          {item.key}={item.value}
                        </Link>
                      ))}
                    </div>
                  </div>
                  <div className="timeline-track">
                    <Link
                      to={`/traces/${summary?.traceId}`}
                      className={`timeline-bar${summary?.errorCount ? ' has-error' : ''}`}
                      style={{ left: `${left}%`, width: `${barWidth}%` }}
                      aria-label={`Открыть трейс ${summary?.traceId}, длительность ${formatNanos(parseDuration(summary?.duration))}`}
                    >
                      <span>{formatNanos(parseDuration(summary?.duration))}</span>
                    </Link>
                    {Boolean(summary?.errorCount) && <span className="timeline-error" title={`Ошибок: ${summary?.errorCount}`}>!</span>}
                  </div>
                </article>
              );
            })}
          </div>
        </>
      )}
    </section>
  );
}
