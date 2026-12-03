import { useEffect, useRef } from 'react';
import { Link } from 'react-router-dom';
import type { AttributeView, SpanView, TraceView } from '../api/client';
import { formatAttributeValue, formatInstant, formatNanos } from '../utils/format';

type Attribute = AttributeView;

function Attributes({ items }: { items: Attribute[] | undefined }) {
  if (!items?.length) return <p className="empty-copy">Атрибутов нет.</p>;
  return (
    <dl className="attribute-list">
      {items.map((attribute) => (
        <div key={`${attribute.key}-${attribute.value}`}>
          <dt>{attribute.key}<span>{attribute.type}</span></dt>
          <dd>{formatAttributeValue(attribute.value)}</dd>
        </div>
      ))}
    </dl>
  );
}

export function SpanDetailsDrawer({ span, trace, onClose }: {
  span: (SpanView & { spanId: string }) | null;
  trace: TraceView;
  onClose: () => void;
}) {
  const dialogRef = useRef<HTMLDialogElement>(null);

  useEffect(() => {
    const dialog = dialogRef.current;
    if (!dialog) return;
    if (span && !dialog.open) dialog.showModal();
    if (!span && dialog.open) dialog.close();
  }, [span]);

  const resource = span?.resource ? trace.resources?.[span.resource] : undefined;

  return (
    <dialog
      ref={dialogRef}
      className="span-drawer"
      aria-labelledby="span-details-title"
      onClose={onClose}
      onCancel={(event) => {
        event.preventDefault();
        onClose();
      }}
    >
      {span && (
        <div className="drawer-content">
          <div className="drawer-header">
            <div>
              <p className="eyebrow">{span.kind} · {span.serviceName}</p>
              <h2 id="span-details-title">{span.name}</h2>
              <code>{span.spanId}</code>
            </div>
            <button type="button" className="button button-icon" aria-label="Закрыть детали спана" onClick={onClose} autoFocus>
              <span aria-hidden="true">×</span>
            </button>
          </div>
          <dl className="drawer-summary">
            <div><dt>Начало (UTC)</dt><dd>{formatInstant(span.start)}</dd></div>
            <div><dt>Длительность</dt><dd>{formatNanos(span.durationNanos)}</dd></div>
            <div><dt>Статус</dt><dd className={span.statusCode === 'ERROR' ? 'error-text' : undefined}>{span.statusCode}{span.statusMessage ? ` · ${span.statusMessage}` : ''}</dd></div>
            <div><dt>Получен</dt><dd>{formatInstant(span.receivedAt)}</dd></div>
          </dl>
          <section>
            <h3>Атрибуты <span className="count-badge">{span.attributes?.length ?? 0}</span></h3>
            <Attributes items={span.attributes} />
          </section>
          <section>
            <h3>События <span className="count-badge">{span.events?.length ?? 0}</span></h3>
            {span.events?.length ? span.events.map((event, index) => (
              <article className="detail-card" key={`${event.name}-${event.time}-${index}`}>
                <strong>{event.name}</strong>
                <time>{formatInstant(event.time)}</time>
                <Attributes items={event.attributes} />
              </article>
            )) : <p className="empty-copy">Событий нет.</p>}
          </section>
          <section>
            <h3>Ссылки <span className="count-badge">{span.links?.length ?? 0}</span></h3>
            {span.links?.length ? span.links.map((link) => (
              <article className="detail-card" key={`${link.traceId}-${link.spanId}`}>
                <Link to={`/traces/${link.traceId}?span=${link.spanId}`}><code>{link.traceId} / {link.spanId}</code></Link>
                {link.traceState && <p className="technical">traceState: {link.traceState}</p>}
                <Attributes items={link.attributes} />
              </article>
            )) : <p className="empty-copy">Связанных спанов нет.</p>}
          </section>
          <section>
            <h3>Resource</h3>
            <p className="technical">{span.resource ?? '—'}{resource?.schemaUrl ? ` · ${resource.schemaUrl}` : ''}</p>
            <Attributes items={resource?.attributes} />
          </section>
          <section>
            <h3>Instrumentation scope</h3>
            <p>{span.scope?.name ?? '—'}{span.scope?.version ? ` · ${span.scope.version}` : ''}</p>
          </section>
        </div>
      )}
    </dialog>
  );
}
