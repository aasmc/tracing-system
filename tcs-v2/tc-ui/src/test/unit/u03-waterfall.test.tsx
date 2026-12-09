import { fireEvent, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { describe, expect, it } from 'vitest';
import type { SpanView, TraceView } from '../../api/client';
import { SHARED_SPAN_ID, loginScenario, rootlessTraceFixture } from '../msw/fixtures';
import { server } from '../msw/server';
import { renderApp } from './renderApp';

const richTrace = loginScenario.traces[1];
const richTraceId = richTrace.traceId!;

function returnTrace(trace: TraceView) {
  server.use(http.get('*/api/v2/traces/:traceId', () => HttpResponse.json(trace)));
}

function largeTrace(): TraceView {
  const parent = richTrace.spans![0];
  const template = richTrace.spans![1];
  const children: SpanView[] = Array.from({ length: 40 }, (_, index) => ({
    ...template,
    spanId: `a${index.toString(16).padStart(15, '0')}`,
    parentSpanId: parent.spanId,
    name: `child-${index}`,
  }));
  return {
    ...richTrace,
    summary: { ...richTrace.summary, spanCount: 41 },
    spans: [parent, ...children],
  };
}

describe('U-03 — waterfall', () => {
  it('вычисляет глубину из parentSpanId даже когда ребёнок идёт перед родителем в списке', async () => {
    const [parent, child] = richTrace.spans!;
    returnTrace({ ...richTrace, spans: [child, parent] });
    renderApp(`/traces/${richTraceId}`);

    const tree = await screen.findByRole('tree', { name: 'Спаны трейса' });
    const items = Array.from(tree.querySelectorAll('[role="treeitem"]'));
    expect(items).toHaveLength(2);
    expect(items[0]).toHaveAttribute('aria-level', '1');
    expect(items[0]).toHaveTextContent('POST /login/otp');
    expect(items[1]).toHaveAttribute('aria-level', '2');
    expect(items[1]).toHaveTextContent('SecondFactorService.verify');
  });

  it('показывает фактическую общую длительность трейса', async () => {
    returnTrace(richTrace);
    renderApp(`/traces/${richTraceId}`);

    expect(await screen.findByText('684.0 мс — общая длительность трейса')).toBeVisible();
    expect(screen.queryByText('0 — общая длительность трейса')).not.toBeInTheDocument();
  });

  it('показывает нулевую длительность пустого и мгновенного трейса без NaN', async () => {
    returnTrace({ ...richTrace, spans: [] });
    const { unmount } = renderApp(`/traces/${richTraceId}`);
    expect(await screen.findByText('0 нс — общая длительность трейса')).toBeVisible();
    unmount();

    returnTrace({
      ...richTrace,
      spans: richTrace.spans!.map((span) => ({ ...span, start: richTrace.spans![0].start, durationNanos: 0 })),
    });
    renderApp(`/traces/${richTraceId}`);
    expect(await screen.findByText('0 нс — общая длительность трейса')).toBeVisible();
    expect(document.querySelector('.waterfall-panel')?.innerHTML).not.toContain('NaN');
  });

  it('показывает partial/rootless и truncated баннеры', async () => {
    returnTrace({ ...rootlessTraceFixture, traceId: richTraceId, truncated: true });
    renderApp(`/traces/${richTraceId}`);

    expect(await screen.findByText(/Показан частичный трейс/)).toBeVisible();
    expect(screen.getByText(/Трейс обрезан по лимиту числа спанов/)).toBeVisible();
    expect(screen.getByRole('heading', { name: 'POST /login', level: 1 })).toBeVisible();
  });

  it('виртуализирует длинный список и сворачивает дочерние строки', async () => {
    const parent = richTrace.spans![0];
    const template = richTrace.spans![1];
    const children: SpanView[] = Array.from({ length: 40 }, (_, index) => ({
      ...template,
      spanId: `a${index.toString(16).padStart(15, '0')}`,
      parentSpanId: parent.spanId,
      name: `child-${index}`,
    }));
    returnTrace({
      ...richTrace,
      summary: { ...richTrace.summary, spanCount: 41 },
      spans: [parent, ...children],
    });
    const user = userEvent.setup();
    renderApp(`/traces/${richTraceId}`);

    const tree = await screen.findByRole('tree', { name: 'Спаны трейса' });
    expect(tree.querySelectorAll('[role="treeitem"]').length).toBeLessThan(41);
    await user.click(screen.getByRole('button', { name: 'Свернуть POST /login/otp' }));
    await waitFor(() => expect(tree.querySelectorAll('[role="treeitem"]')).toHaveLength(1));
    expect(screen.queryByText('child-0')).not.toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Развернуть POST /login/otp' }));
    expect(await screen.findByText('child-0')).toBeVisible();
  });

  it('поздний deep link прокручивает виртуализированный список, рендерит highlight и открывает drawer', async () => {
    const trace = largeTrace();
    const lateSpanId = trace.spans![40].spanId!;
    returnTrace(trace);
    renderApp(`/traces/${richTraceId}?span=${lateSpanId}`);

    expect(await screen.findByRole('dialog', { name: 'child-39' })).toBeVisible();
    const selected = await screen.findByRole('treeitem', { selected: true });
    expect(selected).toHaveTextContent('child-39');
    expect(selected).toBeVisible();
    expect((document.querySelector('.waterfall-viewport') as HTMLElement).scrollTop).toBeGreaterThan(0);
  });

  it('roving focus поддерживает Up/Down/Home/End, стрелки раскрытия и Enter с прокруткой новых строк', async () => {
    returnTrace(largeTrace());
    const user = userEvent.setup();
    renderApp(`/traces/${richTraceId}`);
    const tree = await screen.findByRole('tree', { name: 'Спаны трейса' });
    expect(tree.querySelectorAll('[role="treeitem"]').length).toBeLessThan(41);
    const rootSelect = screen.getByRole('button', { name: /^POST \/login\/otp/ });
    rootSelect.focus();

    await user.keyboard('{ArrowDown}');
    expect(screen.getByRole('treeitem', { name: /child-0/ })).toHaveFocus();
    await user.keyboard('{ArrowUp}');
    expect(screen.getByRole('treeitem', { name: /POST \/login\/otp/ })).toHaveFocus();
    await user.keyboard('{End}');
    const last = screen.getByRole('treeitem', { name: /child-39/ });
    expect(last).toHaveFocus();
    expect((tree as HTMLElement).scrollTop).toBeGreaterThan(0);
    await user.keyboard('{Home}');
    const root = screen.getByRole('treeitem', { name: /POST \/login\/otp/ });
    expect(root).toHaveFocus();

    await user.keyboard('{ArrowLeft}');
    expect(root).toHaveAttribute('aria-expanded', 'false');
    await user.keyboard('{ArrowRight}');
    expect(root).toHaveAttribute('aria-expanded', 'true');
    await user.keyboard('{ArrowRight}');
    expect(screen.getByRole('treeitem', { name: /child-0/ })).toHaveFocus();
    await user.keyboard('{ArrowLeft}');
    expect(root).toHaveFocus();
    await user.keyboard('{Enter}');
    expect(await screen.findByRole('dialog', { name: 'POST /login/otp' })).toBeVisible();
    expect(window.location.search).toBe(`?span=${richTrace.spans![0].spanId}`);
  });

  it('после ручной прокрутки сохраняет один видимый tab stop и принимает фокус/стрелки при Tab re-entry', async () => {
    returnTrace(largeTrace());
    const user = userEvent.setup();
    renderApp(`/traces/${richTraceId}`);
    const tree = await screen.findByRole('tree', { name: 'Спаны трейса' });
    const root = screen.getByRole('treeitem', { name: /POST \/login\/otp/ });
    root.focus();

    fireEvent.scroll(tree, { target: { scrollTop: 20 * 64 } });
    await waitFor(() => expect(screen.queryByRole('treeitem', { name: /POST \/login\/otp/ })).not.toBeInTheDocument());
    expect(await screen.findByRole('treeitem', { name: /child-13/ })).toBeVisible();
    const outside = await screen.findByRole('link', { name: /idp\.login/ });
    outside.focus();
    await user.tab();

    const fallback = screen.getByRole('treeitem', { name: /child-13/ });
    expect(fallback).toHaveFocus();
    expect(tree.querySelectorAll('[role="treeitem"][tabindex="0"]')).toHaveLength(1);
    expect(fallback).toHaveAttribute('tabindex', '0');
    expect(tree.querySelectorAll('[role="treeitem"]').length).toBeLessThan(41);
    await user.keyboard('{ArrowDown}');
    expect(screen.getByRole('treeitem', { name: /child-14/ })).toHaveFocus();
  });

  it('выделяет спан и открывает drawer непосредственно из ?span=', async () => {
    renderApp(`/traces/${richTraceId}?span=${SHARED_SPAN_ID}`);

    expect(await screen.findByRole('dialog', { name: 'SecondFactorService.verify' })).toBeVisible();
    const selected = screen.getByRole('treeitem', { selected: true });
    expect(selected).toHaveTextContent('SecondFactorService.verify');
    expect(selected).toHaveAttribute('aria-level', '2');
  });
});
