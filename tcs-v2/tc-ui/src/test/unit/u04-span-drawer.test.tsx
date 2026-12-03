import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { SHARED_SPAN_ID, loginScenario } from '../msw/fixtures';
import { renderApp } from './renderApp';

const trace = loginScenario.traces[1];
const traceId = trace.traceId!;

function expectAttribute(dialog: HTMLElement, key: string, type: string, value: string) {
  const term = within(dialog).getByText(key);
  expect(term).toHaveTextContent(type);
  expect(term.closest('div')?.querySelector('dd')).toHaveTextContent(value);
}

describe('U-04 — детали спана', () => {
  it('показывает null/int/bytes/kvlist/array, события, ссылки, resource и scope', async () => {
    renderApp(`/traces/${traceId}?span=${SHARED_SPAN_ID}`);
    const dialog = await screen.findByRole('dialog', { name: 'SecondFactorService.verify' });

    expectAttribute(dialog, 'test.empty', 'empty', 'null');
    expectAttribute(dialog, 'test.retry_count', 'int', '2');
    expectAttribute(dialog, 'test.bytes', 'bytes', 'AQID');
    expectAttribute(dialog, 'test.kvlist', 'kvlist', '{"attempt":"2","cached":true}');
    expectAttribute(dialog, 'test.array', 'array', '["one",2,true]');
    expect(within(dialog).getByText('exception')).toBeVisible();
    expect(within(dialog).getByText('java.lang.IllegalStateException')).toBeVisible();
    expect(within(dialog).getByRole('link', { name: new RegExp(`${loginScenario.traces[2].traceId} /`) })).toBeVisible();
    expect(within(dialog).getByText('traceState: congo=t61rcWkgMzE')).toBeVisible();
    expect(within(dialog).getByText('auth-h1')).toBeVisible();
    expect(within(dialog).getByText(/https:\/\/opentelemetry.io\/schemas\/1.24.0/)).toBeVisible();
    expect(within(dialog).getByText('io.micrometer.tracing · 1.3.0')).toBeVisible();
    expect(within(dialog).getByRole('button', { name: 'Закрыть детали спана' })).toBeVisible();
  });

  it('закрывается кнопкой и cancel/Escape-событием с восстановлением фокуса и очисткой ?span=', async () => {
    const user = userEvent.setup();
    renderApp(`/traces/${traceId}`);
    const rootButton = await screen.findByRole('button', { name: 'Детали спана POST /login/otp' });
    await user.click(rootButton);
    const rootDialog = await screen.findByRole('dialog', { name: 'POST /login/otp' });
    expect(rootDialog).toHaveAttribute('open');
    await user.click(within(rootDialog).getByRole('button', { name: 'Закрыть детали спана' }));
    await waitFor(() => expect(rootDialog).not.toHaveAttribute('open'));
    expect(rootButton).toHaveFocus();
    expect(window.location.search).toBe('');

    const childButton = screen.getByRole('button', { name: 'Детали спана SecondFactorService.verify' });
    await user.click(childButton);
    const childDialog = await screen.findByRole('dialog', { name: 'SecondFactorService.verify' });
    fireEvent(childDialog, new Event('cancel', { cancelable: true }));
    await waitFor(() => expect(childDialog).not.toHaveAttribute('open'));
    expect(childButton).toHaveFocus();
    expect(window.location.search).toBe('');
  });
});
