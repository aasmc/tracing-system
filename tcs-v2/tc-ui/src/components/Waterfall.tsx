import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { KeyboardEvent as ReactKeyboardEvent } from 'react';
import type { SpanView, TraceView } from '../api/client';
import { formatNanos } from '../utils/format';

interface TreeNode {
  span: SpanView & { spanId: string };
  depth: number;
  children: TreeNode[];
}

interface FlatNode {
  node: TreeNode;
  hasChildren: boolean;
  expanded: boolean;
}

const ROW_HEIGHT = 64;
const VIEWPORT_HEIGHT = 480;
const OVERSCAN = 6;

export function Waterfall({ trace, selectedSpanId, onSelect }: {
  trace: TraceView;
  selectedSpanId: string | null;
  onSelect: (spanId: string) => void;
}) {
  const spans = useMemo(
    () => (trace.spans ?? []).filter((span): span is SpanView & { spanId: string } => Boolean(span.spanId)),
    [trace.spans],
  );
  const [expanded, setExpanded] = useState<Set<string>>(() => new Set(spans.map((span) => span.spanId)));
  const [scrollTop, setScrollTop] = useState(0);
  const [focusedSpanId, setFocusedSpanId] = useState<string | null>(selectedSpanId ?? spans[0]?.spanId ?? null);
  const viewportRef = useRef<HTMLDivElement>(null);
  const rowRefs = useRef(new Map<string, HTMLDivElement>());
  const focusPending = useRef(false);

  useEffect(() => {
    setExpanded(new Set(spans.map((span) => span.spanId)));
    setScrollTop(0);
    setFocusedSpanId(selectedSpanId ?? spans[0]?.spanId ?? null);
    if (viewportRef.current) viewportRef.current.scrollTop = 0;
  }, [spans]);

  const roots = useMemo(() => {
    const nodes = new Map<string, TreeNode>();
    spans.forEach((span) => nodes.set(span.spanId, { span, depth: 0, children: [] }));
    const result: TreeNode[] = [];
    for (const node of nodes.values()) {
      const parent = node.span.parentSpanId ? nodes.get(node.span.parentSpanId) : undefined;
      if (parent && parent !== node) parent.children.push(node);
      else result.push(node);
    }
    const sortAndSetDepth = (items: TreeNode[], depth: number) => {
      items.sort((a, b) => Date.parse(a.span.start ?? '') - Date.parse(b.span.start ?? ''));
      for (const item of items) {
        item.depth = depth;
        sortAndSetDepth(item.children, depth + 1);
      }
    };
    sortAndSetDepth(result, 0);
    return result;
  }, [spans]);

  const visible = useMemo(() => {
    const result: FlatNode[] = [];
    const visit = (node: TreeNode) => {
      const isExpanded = expanded.has(node.span.spanId);
      result.push({ node, hasChildren: node.children.length > 0, expanded: isExpanded });
      if (isExpanded) node.children.forEach(visit);
    };
    roots.forEach(visit);
    return result;
  }, [expanded, roots]);

  const timing = useMemo(() => {
    const intervals = spans.map((span) => {
      const start = Date.parse(span.start ?? '');
      const end = start + Number(span.durationNanos ?? 0) / 1_000_000;
      return { start, end };
    }).filter((interval) => Number.isFinite(interval.start) && Number.isFinite(interval.end));
    if (intervals.length === 0) return { start: 0, width: 0 };
    const start = Math.min(...intervals.map((interval) => interval.start));
    const end = Math.max(...intervals.map((interval) => interval.end));
    return { start, width: Math.max(end - start, 0) };
  }, [spans]);

  const toggle = useCallback((spanId: string) => {
    setExpanded((current) => {
      const next = new Set(current);
      if (next.has(spanId)) next.delete(spanId);
      else next.add(spanId);
      return next;
    });
  }, []);

  const scrollRowIntoView = useCallback((index: number) => {
    const viewport = viewportRef.current;
    if (!viewport || index < 0) return;
    const rowTop = index * ROW_HEIGHT;
    const currentTop = viewport.scrollTop;
    const viewportHeight = viewport.clientHeight || VIEWPORT_HEIGHT;
    let nextTop = currentTop;
    if (rowTop < currentTop) nextTop = rowTop;
    else if (rowTop + ROW_HEIGHT > currentTop + viewportHeight) nextTop = rowTop + ROW_HEIGHT - viewportHeight;
    if (nextTop !== currentTop) {
      viewport.scrollTop = nextTop;
      setScrollTop(nextTop);
    }
  }, []);

  useEffect(() => {
    if (!selectedSpanId) return;
    scrollRowIntoView(visible.findIndex((item) => item.node.span.spanId === selectedSpanId));
  }, [scrollRowIntoView, selectedSpanId, visible]);

  const focusRow = useCallback((index: number) => {
    const target = visible[Math.max(0, Math.min(index, visible.length - 1))];
    if (!target) return;
    const spanId = target.node.span.spanId;
    focusPending.current = true;
    setFocusedSpanId(spanId);
    scrollRowIntoView(Math.max(0, Math.min(index, visible.length - 1)));
    const row = rowRefs.current.get(spanId);
    if (row) {
      row.focus();
      focusPending.current = false;
    }
  }, [scrollRowIntoView, visible]);

  const first = Math.max(0, Math.floor(scrollTop / ROW_HEIGHT) - OVERSCAN);
  const last = Math.min(visible.length, Math.ceil((scrollTop + VIEWPORT_HEIGHT) / ROW_HEIGHT) + OVERSCAN);
  const rememberedIndex = visible.findIndex((item) => item.node.span.spanId === focusedSpanId);
  const tabStopIndex = Math.min(Math.max(rememberedIndex, first), last - 1);
  const tabStopSpanId = visible[tabStopIndex]?.node.span.spanId ?? null;

  useEffect(() => {
    if (!focusPending.current || !focusedSpanId) return;
    const row = rowRefs.current.get(focusedSpanId);
    if (row) {
      row.focus();
      focusPending.current = false;
    }
  }, [first, focusedSpanId, last]);

  const handleKeyDown = (event: ReactKeyboardEvent<HTMLDivElement>) => {
    const element = event.target as HTMLElement;
    const item = element.closest<HTMLElement>('[role="treeitem"]');
    const spanId = item?.dataset.spanId;
    if (!item || !spanId) return;
    const index = visible.findIndex((entry) => entry.node.span.spanId === spanId);
    if (index < 0) return;
    const current = visible[index];

    switch (event.key) {
      case 'ArrowDown':
        event.preventDefault();
        focusRow(index + 1);
        break;
      case 'ArrowUp':
        event.preventDefault();
        focusRow(index - 1);
        break;
      case 'Home':
        event.preventDefault();
        focusRow(0);
        break;
      case 'End':
        event.preventDefault();
        focusRow(visible.length - 1);
        break;
      case 'ArrowLeft': {
        event.preventDefault();
        if (current.hasChildren && current.expanded) {
          toggle(spanId);
        } else {
          const parentId = current.node.span.parentSpanId;
          if (parentId) focusRow(visible.findIndex((entry) => entry.node.span.spanId === parentId));
        }
        break;
      }
      case 'ArrowRight':
        event.preventDefault();
        if (current.hasChildren && !current.expanded) toggle(spanId);
        else if (current.hasChildren) focusRow(index + 1);
        break;
      case 'Enter':
      case ' ':
        if (event.target === item) {
          event.preventDefault();
          onSelect(spanId);
        }
        break;
    }
  };

  return (
    <section className="panel waterfall-panel" aria-labelledby="waterfall-title">
      <div className="section-heading">
        <div>
          <p className="eyebrow">Водопад · {visible.length} строк</p>
          <h2 id="waterfall-title">Дерево спанов</h2>
        </div>
        <span className="technical-label">{formatNanos(timing.width * 1_000_000)} — общая длительность трейса</span>
      </div>
      <div className="waterfall-labels" aria-hidden="true"><span>Спан / сервис</span><span>Относительное время</span></div>
      <div
        ref={viewportRef}
        className="waterfall-viewport"
        role="tree"
        aria-label="Спаны трейса"
        onScroll={(event) => setScrollTop(event.currentTarget.scrollTop)}
        onKeyDown={handleKeyDown}
      >
        <div className="waterfall-spacer" style={{ height: visible.length * ROW_HEIGHT }}>
          {visible.slice(first, last).map(({ node, hasChildren, expanded: isExpanded }, offset) => {
            const { span, depth } = node;
            const index = first + offset;
            const spanStart = Date.parse(span.start ?? '');
            const left = Number.isFinite(timing.start) ? Math.max(0, (spanStart - timing.start) / Math.max(timing.width, 1) * 100) : 0;
            const width = Math.max(0.6, Number(span.durationNanos ?? 0) / 1_000_000 / Math.max(timing.width, 1) * 100);
            const selected = selectedSpanId === span.spanId;
            return (
              <div
                ref={(element) => {
                  if (element) rowRefs.current.set(span.spanId, element);
                  else rowRefs.current.delete(span.spanId);
                }}
                className={`waterfall-row${selected ? ' is-selected' : ''}${span.statusCode === 'ERROR' ? ' has-error' : ''}`}
                style={{ transform: `translateY(${index * ROW_HEIGHT}px)` }}
                role="treeitem"
                aria-level={depth + 1}
                aria-selected={selected}
                aria-expanded={hasChildren ? isExpanded : undefined}
                tabIndex={tabStopSpanId === span.spanId ? 0 : -1}
                data-span-id={span.spanId}
                onFocus={() => setFocusedSpanId(span.spanId)}
                key={span.spanId}
              >
                <div className="span-label" style={{ paddingLeft: `${depth * 20 + 8}px` }}>
                  {hasChildren ? (
                    <button
                      type="button"
                      className="tree-toggle"
                      aria-label={`${isExpanded ? 'Свернуть' : 'Развернуть'} ${span.name}`}
                      onClick={() => toggle(span.spanId)}
                      tabIndex={-1}
                    >
                      <span aria-hidden="true">{isExpanded ? '▾' : '▸'}</span>
                    </button>
                  ) : <span className="tree-spacer" aria-hidden="true" />}
                  <button type="button" className="span-select" tabIndex={-1} onClick={() => onSelect(span.spanId)}>
                    <strong>{span.name}</strong>
                    <span>{span.serviceName} · {span.kind}</span>
                  </button>
                </div>
                <button type="button" className="span-track" tabIndex={-1} onClick={() => onSelect(span.spanId)} aria-label={`Детали спана ${span.name}`}>
                  <span className="span-bar" style={{ left: `${left}%`, width: `${Math.min(width, 100 - left)}%` }} />
                  <span className="span-duration">{formatNanos(span.durationNanos)}</span>
                </button>
              </div>
            );
          })}
        </div>
      </div>
    </section>
  );
}
