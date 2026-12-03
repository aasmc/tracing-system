import { http, HttpResponse, delay } from 'msw';
import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { problemFixtures, SESSION_KEY, loginScenario } from '../msw/fixtures';
import { server } from '../msw/server';
import { renderSearchApp } from './renderApp';

async function fillCriterion(row: number, key: string, value: string, user: ReturnType<typeof userEvent.setup>) {
  await user.type(screen.getByLabelText(`Ключ атрибута ${row}`), key);
  await user.type(screen.getByLabelText(`Значение ${row}`), value);
}

describe('U-02 — поиск по атрибутам', () => {
  it('добавляет/удаляет строки, предлагает ключи и отправляет повторные значения как отдельные параметры', async () => {
    const user = userEvent.setup();
    await renderSearchApp();
    await waitFor(() => expect(document.querySelectorAll('#searchable-attribute-keys option')).toHaveLength(5));
    const options = Array.from(document.querySelectorAll<HTMLOptionElement>('#searchable-attribute-keys option'));
    expect(options.map((option) => option.value)).toContain(SESSION_KEY);

    await user.click(screen.getByRole('button', { name: 'Добавить критерий' }));
    expect(screen.getByLabelText('Ключ атрибута 2')).toBeInTheDocument();
    await fillCriterion(1, SESSION_KEY, loginScenario.session, user);
    await fillCriterion(2, SESSION_KEY, loginScenario.session, user);
    const requests: string[] = [];
    const listener = ({ request }: { request: Request }) => {
      if (new URL(request.url).pathname === '/api/v2/traces') requests.push(request.url);
    };
    server.events.on('request:start', listener);
    try {
      await user.click(screen.getByRole('button', { name: 'Найти трейсы' }));
      await screen.findByRole('heading', { name: 'Найденные трейсы' });
      await waitFor(() => expect(requests).toHaveLength(1));
      const params = new URL(requests[0]).searchParams;
      expect(params.getAll(`attr.${SESSION_KEY}`)).toEqual([loginScenario.session, loginScenario.session]);
      expect(screen.getAllByRole('row')).toHaveLength(3);
    } finally {
      server.events.removeListener('request:start', listener);
    }

    await user.click(screen.getByRole('button', { name: 'Удалить критерий 2' }));
    expect(screen.queryByLabelText('Ключ атрибута 2')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Удалить критерий 1' })).toBeDisabled();
  });

  it('передаёт UTC-диапазон, показывает Warning и загружает страницы до последнего cursor', async () => {
    const user = userEvent.setup();
    await renderSearchApp();
    await fillCriterion(1, SESSION_KEY, loginScenario.session, user);
    await user.type(screen.getByLabelText('Начало (UTC)'), '2026-11-27T23:00:00');
    await user.type(screen.getByLabelText('Конец (UTC)'), '2026-11-28T10:00:00');
    await user.clear(screen.getByLabelText('На странице'));
    await user.type(screen.getByLabelText('На странице'), '1');
    const requests: string[] = [];
    const listener = ({ request }: { request: Request }) => {
      if (new URL(request.url).pathname === '/api/v2/traces') requests.push(request.url);
    };
    server.events.on('request:start', listener);
    try {
      await user.click(screen.getByRole('button', { name: 'Найти трейсы' }));
      expect(await screen.findByText(/from clamped to the retention window/)).toBeVisible();
      expect(screen.getAllByRole('row')).toHaveLength(2);
      const firstParams = new URL(requests[0]).searchParams;
      expect(firstParams.get('from')).toBe('2026-11-27T23:00:00.000Z');
      expect(firstParams.get('to')).toBe('2026-11-28T10:00:00.000Z');

      await user.click(screen.getByRole('button', { name: 'Загрузить ещё' }));
      await waitFor(() => expect(screen.getAllByRole('row')).toHaveLength(3));
      expect(screen.queryByRole('button', { name: 'Загрузить ещё' })).not.toBeInTheDocument();
      expect(requests).toHaveLength(2);
      const cursor = new URL(requests[1]).searchParams.get('cursor');
      expect(cursor).toMatch(/^[A-Za-z0-9_-]{43}$/);
      expect(cursor).not.toBe(loginScenario.traces[1].traceId);
      expect(Buffer.from(cursor!, 'base64url').toString('utf8')).toBe(loginScenario.traces[1].traceId);
    } finally {
      server.events.removeListener('request:start', listener);
    }
  });

  it('показывает loading при задержанном ответе', async () => {
    const user = userEvent.setup();
    server.use(http.get('*/api/v2/traces', async () => {
      await delay(100);
      return HttpResponse.json({ traces: [], nextCursor: null });
    }));
    await renderSearchApp();
    await fillCriterion(1, 'user_id', loginScenario.user, user);
    await user.click(screen.getByRole('button', { name: 'Найти трейсы' }));
    expect(await screen.findByRole('button', { name: 'Ищем…' })).toBeDisabled();
    expect(await screen.findByText('Совпадений нет')).toBeVisible();
  });

  it('показывает пустой результат', async () => {
    const user = userEvent.setup();
    await renderSearchApp();
    await fillCriterion(1, SESSION_KEY, 'unknown-session', user);
    await user.click(screen.getByRole('button', { name: 'Найти трейсы' }));
    const panel = await screen.findByRole('heading', { name: 'Найденные трейсы' });
    expect(panel.parentElement?.parentElement).toHaveTextContent('Совпадений нет');
  });

  it('показывает ошибку поиска без потери формы', async () => {
    const user = userEvent.setup();
    server.use(http.get('*/api/v2/traces', () => HttpResponse.json(problemFixtures.queryTimeout, { status: 503 })));
    await renderSearchApp();
    await fillCriterion(1, SESSION_KEY, loginScenario.session, user);
    await user.click(screen.getByRole('button', { name: 'Найти трейсы' }));

    const alert = await screen.findByRole('alert', { name: 'Запрос занял слишком много времени' });
    expect(within(alert).getByText(/Добавьте критерий или сузьте временной диапазон/)).toBeVisible();
    expect(screen.getByLabelText('Значение 1')).toHaveValue(loginScenario.session);
  });
});
