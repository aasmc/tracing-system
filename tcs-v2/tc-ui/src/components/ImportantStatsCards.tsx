import type { ImportantTraceStatsResponse } from '../api/client';
import { formatInstant } from '../utils/format';

export function ImportantStatsCards({ stats }: { stats: ImportantTraceStatsResponse }) {
  const rate = new Intl.NumberFormat('ru-RU', { style: 'percent', maximumFractionDigits: 1 }).format(stats.errorRate ?? 0);
  return (
    <section aria-label="Статистика важных трейсов">
      <div className="important-stats">
        <article><span>Всего</span><strong>{stats.total ?? 0}</strong></article>
        <article className={stats.errors ? 'has-error' : undefined}><span>С ошибками</span><strong aria-label={`Трейсов с ошибками: ${stats.errors ?? 0}`}>{stats.errors ?? 0}</strong></article>
        <article><span>Доля ошибок</span><strong>{rate}</strong></article>
      </div>
      <p className="field-hint">Период: {formatInstant(stats.from)} — {formatInstant(stats.to)} · данные на {formatInstant(stats.dataAsOf)}</p>
    </section>
  );
}
