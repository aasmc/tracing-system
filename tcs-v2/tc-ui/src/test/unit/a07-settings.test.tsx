import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { delay, http, HttpResponse } from 'msw';
import { describe, expect, it } from 'vitest';
import type { AnalyticsWidgetCreateRequest, AnalyticsWidgetUpdateRequest } from '../../api/client';
import { server } from '../msw/server';
import { fakeUser, oidcController } from './oidcManagerFake';
import { renderApp } from './renderApp';

const conflict = { title: 'SETTINGS_VERSION_CONFLICT', status: 409, code: 'SETTINGS_VERSION_CONFLICT', detail: 'Stale version' };

async function renderAdminSettings() {
  oidcController.currentUser = fakeUser('admin-token', undefined, 'openid profile tcs.read tcs.admin');
  renderApp('/settings');
  expect(await screen.findByRole('heading', { name: 'Виджеты аналитики' })).toBeVisible();
  await screen.findByRole('heading', { name: 'Статистика по client_id' });
}

describe('A7 — настройки и admin capability', () => {
  it('reader не видит Settings navigation и получает явный отказ без settings API requests', async () => {
    const requests: string[] = [];
    const listener = ({ request }: { request: Request }) => requests.push(new URL(request.url).pathname);
    server.events.on('request:start', listener);
    try {
      renderApp('/settings');
      expect(await screen.findByRole('heading', { name: 'Недостаточно прав' })).toBeVisible();
      expect(screen.getByText(/нет области tcs.admin/)).toBeVisible();
      expect(screen.queryByRole('link', { name: 'Настройки' })).not.toBeInTheDocument();
      expect(screen.queryByRole('button', { name: 'Новый виджет' })).not.toBeInTheDocument();
      expect(requests).not.toContain('/api/v2/analytics/widgets');
      expect(requests).not.toContain('/api/v2/important-rules');
    } finally {
      server.events.removeListener('request:start', listener);
    }
  });

  it('admin создаёт generic widget и видит его на dashboard без пересборки', async () => {
    const user = userEvent.setup();
    await renderAdminSettings();
    expect(screen.getByRole('link', { name: 'Настройки' })).toBeVisible();
    await user.click(screen.getByRole('button', { name: 'Новый виджет' }));
    await user.type(screen.getByLabelText('Название виджета'), 'Generic client stats');
    await user.type(screen.getByLabelText('Ключ группировки'), 'client_id');
    await user.click(screen.getByRole('button', { name: 'Создать виджет' }));

    expect(await screen.findByRole('heading', { name: 'Generic client stats' })).toBeVisible();
    await user.click(screen.getByRole('link', { name: 'Аналитика' }));
    expect(await screen.findByRole('heading', { name: 'Generic client stats' })).toBeVisible();
    expect(screen.getAllByText('bookstore-web').length).toBeGreaterThan(0);
  });

  it('редактирует виджет с version и подсказывает значения attribute API', async () => {
    const user = userEvent.setup();
    await renderAdminSettings();
    await user.click(screen.getByRole('button', { name: 'Изменить виджет Статистика по client_id' }));
    await user.clear(screen.getByLabelText('Название виджета'));
    await user.type(screen.getByLabelText('Название виджета'), 'Клиенты обновлено');
    await user.click(screen.getByRole('button', { name: 'Добавить критерий' }));
    await user.type(screen.getByLabelText('Ключ критерия 1'), 'client_id');
    await user.type(screen.getByLabelText('Значение критерия 1'), 'book');
    await waitFor(() => expect(Array.from(document.querySelectorAll<HTMLOptionElement>('datalist option')).some((option) => option.value === 'bookstore-web')).toBe(true));
    await user.click(screen.getByRole('button', { name: 'Сохранить виджет' }));

    expect(await screen.findByRole('heading', { name: 'Клиенты обновлено' })).toBeVisible();
    expect(screen.getByText(/порядок 10 · версия 2/)).toBeVisible();
    expect(screen.getByText(/client_id=book/)).toBeVisible();
  });

  it('удаляет виджет только после подтверждения', async () => {
    const user = userEvent.setup();
    await renderAdminSettings();
    const remove = screen.getByRole('button', { name: 'Удалить виджет Статистика по client_id' });
    await user.click(remove);
    expect(screen.getByText(/Удалить виджет «Статистика по client_id»/)).toBeVisible();
    await user.click(screen.getByRole('button', { name: 'Отмена' }));
    expect(screen.queryByText(/Удалить виджет «Статистика по client_id»/)).not.toBeInTheDocument();
    await user.click(remove);
    await user.click(screen.getByRole('button', { name: 'Подтвердить удаление Статистика по client_id' }));
    await waitFor(() => expect(screen.queryByRole('heading', { name: 'Статистика по client_id' })).not.toBeInTheDocument());
  });

  it('создаёт important rule с упорядоченными AND-критериями и retention', async () => {
    const user = userEvent.setup();
    await renderAdminSettings();
    await user.click(screen.getByRole('button', { name: 'Новое правило' }));
    await user.type(screen.getByLabelText('Название правила'), 'Критичные клиенты');
    await user.clear(screen.getByLabelText('Срок хранения (ISO-8601)'));
    await user.type(screen.getByLabelText('Срок хранения (ISO-8601)'), 'P30D');
    await user.type(screen.getByLabelText('Ключ критерия 1'), 'client_id');
    await user.type(screen.getByLabelText('Значение критерия 1'), 'bookstore');
    await user.click(screen.getByRole('button', { name: 'Создать правило' }));

    expect(await screen.findByRole('heading', { name: 'Критичные клиенты' })).toBeVisible();
    expect(screen.getByText('P30D')).toBeVisible();
    expect(screen.getByText('client_id=bookstore')).toBeVisible();
  });

  it('редактирует и удаляет important rule', async () => {
    const user = userEvent.setup();
    await renderAdminSettings();
    await user.click(screen.getByRole('button', { name: 'Изменить правило Ошибки авторизации' }));
    await user.clear(screen.getByLabelText('Название правила'));
    await user.type(screen.getByLabelText('Название правила'), 'Правило обновлено');
    await user.click(screen.getByRole('button', { name: 'Сохранить правило' }));
    expect(await screen.findByRole('heading', { name: 'Правило обновлено' })).toBeVisible();
    expect(screen.getByRole('heading', { name: 'Правило обновлено' }).closest('article')).toHaveTextContent('версия 3');
    await user.click(screen.getByRole('button', { name: 'Удалить правило Правило обновлено' }));
    await user.click(screen.getByRole('button', { name: 'Подтвердить удаление Правило обновлено' }));
    await waitFor(() => expect(screen.queryByRole('heading', { name: 'Правило обновлено' })).not.toBeInTheDocument());
  });

  it('создаёт OPERATIONS со «Все определения» и отправляет definitionName:null', async () => {
    const user = userEvent.setup();
    await renderAdminSettings();
    let requestBody: AnalyticsWidgetCreateRequest | null = null;
    server.use(http.post('*/api/v2/analytics/widgets', async ({ request }) => {
      requestBody = await request.json() as AnalyticsWidgetCreateRequest;
      return HttpResponse.json({
        ...requestBody,
        id: '00000000-0000-4000-8000-000000000101',
        version: 1,
        createdAt: '2026-11-28T10:01:00Z',
        updatedAt: '2026-11-28T10:01:00Z',
        criteria: requestBody.criteria ?? [],
      }, { status: 201 });
    }));

    await user.click(screen.getByRole('button', { name: 'Новый виджет' }));
    await user.type(screen.getByLabelText('Название виджета'), 'Все операции');
    await user.selectOptions(screen.getByLabelText('Тип метрики'), 'OPERATIONS');
    await user.selectOptions(screen.getByLabelText('Определение операции'), '');
    expect(screen.getByRole('option', { name: 'Все определения' })).toBeVisible();
    await user.click(screen.getByRole('button', { name: 'Создать виджет' }));

    await waitFor(() => expect(requestBody).not.toBeNull());
    expect(requestBody).toMatchObject({ metricType: 'OPERATIONS', definitionName: null });
    await waitFor(() => expect(screen.queryByRole('form', { name: 'Новый виджет аналитики' })).not.toBeInTheDocument());
  });

  it('редактирует OPERATIONS в «Все определения» и сохраняет definitionName:null с version', async () => {
    const user = userEvent.setup();
    await renderAdminSettings();
    let requestBody: AnalyticsWidgetUpdateRequest | null = null;
    server.use(http.put('*/api/v2/analytics/widgets/:id', async ({ request }) => {
      requestBody = await request.json() as AnalyticsWidgetUpdateRequest;
      return HttpResponse.json({
        ...requestBody,
        id: '00000000-0000-4000-8000-000000000003',
        version: 2,
        createdAt: '2026-11-28T08:00:00Z',
        updatedAt: '2026-11-28T10:02:00Z',
        criteria: requestBody.criteria ?? [],
      });
    }));

    await user.click(screen.getByRole('button', { name: 'Изменить виджет Операции входа' }));
    expect(screen.getByLabelText('Определение операции')).toHaveValue('idp.login');
    await user.selectOptions(screen.getByLabelText('Определение операции'), '');
    expect(screen.getByRole('option', { name: 'Все определения' })).toBeVisible();
    await user.click(screen.getByRole('button', { name: 'Сохранить виджет' }));

    await waitFor(() => expect(requestBody).not.toBeNull());
    expect(requestBody).toMatchObject({ metricType: 'OPERATIONS', definitionName: null, version: 1 });
    expect(await screen.findByRole('heading', { name: 'Операции входа' })).toBeVisible();
  });

  it('клиентская валидация не отправляет пустой widget', async () => {
    const user = userEvent.setup();
    await renderAdminSettings();
    await user.click(screen.getByRole('button', { name: 'Новый виджет' }));
    await user.click(screen.getByRole('button', { name: 'Создать виджет' }));
    expect(await screen.findByText('Укажите название виджета')).toBeVisible();
  });

  it('409 при обновлении показывает reload/current-version действие', async () => {
    const user = userEvent.setup();
    await renderAdminSettings();
    await user.click(screen.getByRole('button', { name: 'Изменить виджет Статистика по client_id' }));
    server.use(http.put('*/api/v2/analytics/widgets/:id', () => HttpResponse.json(conflict, { status: 409 })));
    await user.click(screen.getByRole('button', { name: 'Сохранить виджет' }));
    expect(await screen.findByText('Настройки уже изменены другим администратором')).toBeVisible();
    await user.click(screen.getByRole('button', { name: 'Загрузить актуальную версию' }));
    await waitFor(() => expect(screen.queryByRole('form', { name: 'Редактирование виджета Статистика по client_id' })).not.toBeInTheDocument());
    expect(screen.getByRole('heading', { name: 'Статистика по client_id' })).toBeVisible();
  });

  it('409 при удалении правила также предлагает актуальную версию', async () => {
    const user = userEvent.setup();
    await renderAdminSettings();
    await user.click(screen.getByRole('button', { name: 'Удалить правило Ошибки авторизации' }));
    server.use(http.delete('*/api/v2/important-rules/:id', () => HttpResponse.json(conflict, { status: 409 })));
    await user.click(screen.getByRole('button', { name: 'Подтвердить удаление Ошибки авторизации' }));
    expect(await screen.findByText('Настройки уже изменены другим администратором')).toBeVisible();
    await user.click(screen.getByRole('button', { name: 'Загрузить актуальную версию' }));
    expect(await screen.findByRole('heading', { name: 'Ошибки авторизации' })).toBeVisible();
  });

  it('показывает серверную ошибку mutation без закрытия формы', async () => {
    const user = userEvent.setup();
    await renderAdminSettings();
    await user.click(screen.getByRole('button', { name: 'Новый виджет' }));
    await user.type(screen.getByLabelText('Название виджета'), 'Серверная ошибка');
    server.use(http.post('*/api/v2/analytics/widgets', () => HttpResponse.json({ title: 'INVALID_REQUEST_PARAMETER', status: 400, code: 'INVALID_REQUEST_PARAMETER', detail: 'Unknown key' }, { status: 400 })));
    await user.click(screen.getByRole('button', { name: 'Создать виджет' }));
    expect(await screen.findByText('Unknown key')).toBeVisible();
    expect(screen.getByRole('form', { name: 'Новый виджет аналитики' })).toBeVisible();
  });

  it('показывает loading и пустые секции настроек', async () => {
    server.use(
      http.get('*/api/v2/analytics/widgets', async () => { await delay(100); return HttpResponse.json([]); }),
      http.get('*/api/v2/important-rules', () => HttpResponse.json([])),
    );
    oidcController.currentUser = fakeUser('admin-token', undefined, 'openid profile tcs.read tcs.admin');
    renderApp('/settings');
    expect(await screen.findByText('Загружаем виджеты…')).toBeVisible();
    expect(await screen.findByText('Виджеты не настроены. Создайте первый.')).toBeVisible();
    expect(screen.getByText('Правила не настроены. Создайте первое.')).toBeVisible();
  });
});
