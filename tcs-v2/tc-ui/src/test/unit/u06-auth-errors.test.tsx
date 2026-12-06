import { act, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { http, HttpResponse } from 'msw';
import { describe, expect, it } from 'vitest';
import { problemFixtures, loginScenario } from '../msw/fixtures';
import { server } from '../msw/server';
import { fakeUser, oidcController } from './oidcManagerFake';
import { renderApp, renderSearchApp } from './renderApp';

const traceId = loginScenario.traces[1].traceId!;

describe('U-06 — OIDC и ошибки доступа', () => {
  it('без пользователя вызывает redirect и сохраняет исходный return-to-path', async () => {
    oidcController.currentUser = null;
    renderApp(`/traces/${traceId}?span=00f067aa0ba902b7`);

    expect(await screen.findByRole('heading', { name: 'Требуется вход' })).toBeVisible();
    const manager = oidcController.latest();
    expect(manager.settings.response_type).toBe('code');
    expect(manager.settings.automaticSilentRenew).toBe(true);
    expect(manager.signinRedirect).toHaveBeenCalledOnce();
    expect(oidcController.redirects[0].state?.returnTo).toBe(`/traces/${traceId}?span=00f067aa0ba902b7`);
  });

  it('обрабатывает login callback и возвращает аутентифицированного пользователя на исходный маршрут', async () => {
    oidcController.currentUser = null;
    oidcController.callbackUser = fakeUser('callback-token', { returnTo: `/traces/${traceId}` });
    renderApp('/auth/callback?code=auth-code&state=state');

    expect(await screen.findByRole('heading', { name: 'POST /login/otp', level: 1 })).toBeVisible();
    expect(oidcController.latest().signinRedirectCallback).toHaveBeenCalledOnce();
    expect(window.location.pathname).toBe(`/traces/${traceId}`);
    expect(window.location.search).toBe('');
    expect(oidcController.currentUser).toMatchObject({ access_token: 'callback-token' });
  });

  it('silent-renew callback успешно обновляет пользователя без основного рендера', async () => {
    const { container } = renderApp('/auth/silent-renew?code=renew-code');

    await waitFor(() => expect(oidcController.latest().signinSilentCallback).toHaveBeenCalledOnce());
    expect(oidcController.currentUser?.access_token).toBe('renewed-token');
    expect(container).toBeEmptyDOMElement();
    expect(oidcController.redirects).toEqual([]);
  });

  it('silent-renew failure обрабатывается без redirect; событие ошибки показывается после потери пользователя', async () => {
    oidcController.silentFailure = new Error('Silent renew rejected');
    const { container, unmount } = renderApp('/auth/silent-renew?code=bad-code');
    await waitFor(() => expect(oidcController.latest().signinSilentCallback).toHaveBeenCalledOnce());
    expect(container).toBeEmptyDOMElement();
    expect(oidcController.redirects).toEqual([]);
    unmount();

    await renderSearchApp();
    const manager = oidcController.latest();
    act(() => {
      manager.events.emitSilentRenewError(new Error('Renewal token expired'));
      manager.events.emitUserUnloaded();
    });
    expect(await screen.findByRole('alert')).toHaveTextContent('Renewal token expired');
    expect(screen.getByRole('heading', { name: 'Требуется вход' })).toBeVisible();
  });

  it('renewal failure при сохранённом пользователе видима, а после expiry очищает stale session и повторяет вход с return-to-path', async () => {
    const user = userEvent.setup();
    let expired = false;
    const retained = fakeUser('retained-token');
    Object.defineProperty(retained, 'expired', { get: () => expired });
    oidcController.currentUser = retained;
    await renderApp(`/traces/${traceId}?span=00f067aa0ba902b7`);
    const manager = oidcController.latest();

    act(() => manager.events.emitSilentRenewError(new Error('Silent renew failed')));
    expect(await screen.findByRole('alert')).toHaveTextContent('Silent renew failed');
    expect(screen.getByRole('heading', { name: 'Требуется повторная аутентификация' })).toBeVisible();
    expect(oidcController.currentUser).toBe(retained);

    expired = true;
    act(() => manager.events.emitSilentRenewError(new Error('Token expired')));
    const recovery = screen.getByRole('button', { name: 'Повторить вход' });
    expect(recovery).toBeVisible();
    await user.click(recovery);
    await waitFor(() => expect(manager.removeUser).toHaveBeenCalledOnce());
    expect(manager.signinRedirect).toHaveBeenCalledOnce();
    expect(oidcController.redirects.at(-1)?.state?.returnTo).toBe(`/traces/${traceId}?span=00f067aa0ba902b7`);
  });

  it('logout вызывает OIDC signout redirect', async () => {
    const user = userEvent.setup();
    await renderSearchApp();
    await user.click(screen.getByRole('button', { name: 'Выйти' }));

    await waitFor(() => expect(oidcController.latest().signoutRedirect).toHaveBeenCalledOnce());
    expect(await screen.findByRole('heading', { name: 'Требуется вход' })).toBeVisible();
  });

  it('показывает dedicated 403 и действие смены учётной записи', async () => {
    server.use(http.get('*/api/v2/traces/:traceId', () => HttpResponse.json(problemFixtures.forbidden, { status: 403 })));
    renderApp(`/traces/${traceId}`);

    const alert = await screen.findByRole('alert', { name: 'Недостаточно прав' });
    expect(alert).toHaveTextContent('токен не содержит необходимую область доступа');
    expect(screen.getByRole('button', { name: 'Войти под другой учётной записью' })).toBeVisible();
  });

  it('одновременные ошибки keys/definitions имеют уникальные IDs и оба доступны по имени', async () => {
    oidcController.currentUser = fakeUser('forbidden');
    renderApp('/search');

    await screen.findAllByRole('alert', { name: 'Недостаточно прав' });
    await waitFor(() => expect(screen.getAllByRole('alert', { name: 'Недостаточно прав' })).toHaveLength(2));
    const alerts = screen.getAllByRole('alert', { name: 'Недостаточно прав' });
    const ids = alerts.map((alert) => alert.getAttribute('aria-labelledby'));
    expect(ids[0]).toBeTruthy();
    expect(ids[1]).toBeTruthy();
    expect(new Set(ids).size).toBe(2);
    expect(document.querySelectorAll('[id="forbidden-title"]')).toHaveLength(0);
  });

  it('показывает helpful 503 с кодом QUERY_TIMEOUT', async () => {
    server.use(http.get('*/api/v2/traces/:traceId', () => HttpResponse.json(problemFixtures.queryTimeout, { status: 503 })));
    renderApp(`/traces/${traceId}`);

    const actual = await screen.findByRole('alert', { name: 'Запрос занял слишком много времени' });
    expect(actual).toHaveTextContent('Добавьте критерий или сузьте временной диапазон');
    expect(actual).toHaveTextContent('QUERY_TIMEOUT');
  });
});
