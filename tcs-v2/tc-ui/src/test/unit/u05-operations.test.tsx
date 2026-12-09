import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { describe, expect, it } from 'vitest';
import {
  CODE_KEY,
  SESSION_KEY,
  emptyOperationFixture,
  loginScenario,
  truncatedOperationFixture,
} from '../msw/fixtures';
import { server } from '../msw/server';
import { renderApp } from './renderApp';

const traceId = loginScenario.traces[1].traceId!;
const operationPath = `/operations/idp.login?key=${SESSION_KEY}&value=${loginScenario.session}`;

describe('U-05 — бизнес-операции', () => {
  it('ведёт от chip трейса к общей оси, тегам связей и отметкам ошибок', async () => {
    const user = userEvent.setup();
    renderApp(`/traces/${traceId}`);
    const chip = await screen.findByRole('link', { name: /idp\.login/ });
    expect(chip).toHaveTextContent(`${loginScenario.session} · 3 трейсов`);
    await user.click(chip);

    expect(await screen.findByRole('heading', { name: 'idp.login', level: 1 })).toBeVisible();
    expect(window.location.pathname).toBe('/operations/idp.login');
    expect(new URLSearchParams(window.location.search).get('key')).toBe(SESSION_KEY);
    expect(screen.getByRole('heading', { name: 'Ход операции' })).toBeVisible();
    expect(screen.getAllByRole('link', { name: /Открыть трейс/ })).toHaveLength(3);
    expect(screen.getAllByRole('link', { name: new RegExp(`${SESSION_KEY}=`) })).toHaveLength(2);
    expect(screen.getAllByRole('link', { name: new RegExp(`${CODE_KEY}=`) })).toHaveLength(2);
    expect(screen.getByText(/В одном или нескольких трейсах операции есть ошибки/)).toBeVisible();
    expect(document.querySelectorAll('.timeline-bar.has-error')).toHaveLength(1);

    const tokenTrace = document.querySelectorAll('.timeline-row')[2];
    const linkedSpan = within(tokenTrace as HTMLElement).getByRole('link', { name: new RegExp(`${CODE_KEY}=`) });
    await user.click(linkedSpan);
    expect(await screen.findByRole('dialog', { name: 'POST /oauth/token' })).toBeVisible();
    expect(window.location.pathname).toBe(`/traces/${loginScenario.traces[2].traceId}`);
    expect(new URLSearchParams(window.location.search).get('span')).toBe(loginScenario.operation.traces?.[2].linkingValues?.[0].spanId);
  });

  it('показывает миллисекунды на общей временной шкале', async () => {
    renderApp(operationPath);

    const axis = await screen.findByRole('heading', { name: 'Ход операции' });
    const timeline = axis.closest('section')!;
    expect(timeline.querySelector('.timeline-axis')?.textContent).toMatch(/09:15:02[.,]130/);
    expect(timeline.querySelector('.timeline-axis')?.textContent).toMatch(/09:15:40[.,]141/);
  });

  it('показывает truncation banner операции', async () => {
    server.use(http.get('*/api/v2/business-operations/:definition', () => HttpResponse.json(truncatedOperationFixture)));
    renderApp(operationPath);

    expect(await screen.findByText(/Операция обрезана по лимиту трейсов/)).toBeVisible();
    expect(screen.getByText(/Проверьте ключи определения/)).toBeVisible();
    expect(screen.getAllByRole('link', { name: /Открыть трейс/ })).toHaveLength(3);
  });

  it('показывает пустую операцию с null-границами без баров', async () => {
    server.use(http.get('*/api/v2/business-operations/:definition', () => HttpResponse.json(emptyOperationFixture)));
    renderApp(operationPath);

    expect(await screen.findByText('Трейсы не найдены')).toBeVisible();
    expect(screen.getByText(/Значение ещё не проиндексировано или уже вышло из окна хранения/)).toBeVisible();
    expect(screen.queryByRole('link', { name: /Открыть трейс/ })).not.toBeInTheDocument();
    expect(document.querySelector('.timeline-axis')).not.toBeInTheDocument();
  });
});
