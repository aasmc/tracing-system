import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { describe, expect, it } from 'vitest';
import { loginScenario } from '../msw/fixtures';
import { server } from '../msw/server';
import { renderApp } from './renderApp';

function operationPath(value: string, spoofed = false) {
  const params = new URLSearchParams({ key: 'idp.auth_session_id', value });
  if (spoofed) params.set('important', 'true');
  return `/operations/idp.login?${params}`;
}

describe('A8 review — авторитетная важность операции', () => {
  it('не показывает Важный ordinary operation даже при spoofed ?important=true', async () => {
    renderApp(operationPath('ordinary-operation', true));
    expect(await screen.findByRole('heading', { name: 'idp.login', level: 1 })).toBeVisible();
    expect(screen.queryByText('Важный', { exact: true })).not.toBeInTheDocument();
  });

  it('не приравнивает partial без server important к важности', async () => {
    renderApp(operationPath('partial-ordinary'));
    expect(await screen.findByRole('heading', { name: 'idp.login', level: 1 })).toBeVisible();
    expect(screen.getByText('Частичная')).toBeVisible();
    expect(screen.queryByText('Важный', { exact: true })).not.toBeInTheDocument();
  });

  it('показывает important non-partial по copied deep link без query flag', async () => {
    renderApp(operationPath('important-nonpartial'));
    expect(await screen.findByRole('heading', { name: 'idp.login', level: 1 })).toBeVisible();
    expect(screen.getByText('Важный')).toBeVisible();
    expect(screen.queryByText('Частичная')).not.toBeInTheDocument();
  });

  it('chip использует server important и ведёт на non-partial detail без query flag', async () => {
    const user = userEvent.setup();
    const operation = { ...loginScenario.operation, important: true, partial: false };
    server.use(
      http.get('*/api/v2/traces/:traceId/business-operations', () => HttpResponse.json([operation])),
      http.get('*/api/v2/business-operations/:definition', () => HttpResponse.json(operation)),
    );
    renderApp(`/traces/${loginScenario.traces[1].traceId}`);
    const chip = await screen.findByRole('link', { name: /idp\.login/ });
    expect(within(chip).getByText('Важный')).toBeVisible();
    expect(chip.getAttribute('href')).not.toContain('important=');
    await user.click(chip);
    expect(await screen.findByRole('heading', { name: 'idp.login', level: 1 })).toBeVisible();
    expect(screen.getByText('Важный')).toBeVisible();
    expect(screen.queryByText('Частичная')).not.toBeInTheDocument();
  });
});
