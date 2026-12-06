import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it } from 'vitest';
import { server } from '../msw/server';
import { SHARED_SPAN_ID, SINGLE_SPAN_ID, loginScenario } from '../msw/fixtures';
import { renderSearchApp } from './renderApp';

const input = () => screen.getByLabelText('ID трейса или спана');
const open = () => screen.getByRole('button', { name: 'Открыть' });

describe('U-01 — поиск по идентификатору', () => {
  it('маршрутизирует uppercase 32-hex к тому же трейсу, сохраняя введённый регистр в URL', async () => {
    const user = userEvent.setup();
    await renderSearchApp();
    const traceId = loginScenario.traces[1].traceId!.toUpperCase();
    await user.type(input(), traceId);
    await user.click(open());

    await screen.findByRole('heading', { name: 'POST /login/otp', level: 1 });
    expect(window.location.pathname).toBe(`/traces/${traceId}`);
    expect(screen.getByRole('tree', { name: 'Спаны трейса' })).toBeInTheDocument();
  });

  it('при одном lowercase 16-hex совпадении открывает трейс и выбранный спан', async () => {
    const user = userEvent.setup();
    await renderSearchApp();
    await user.type(input(), SINGLE_SPAN_ID);
    await user.click(open());

    await screen.findByRole('dialog');
    expect(window.location.pathname).toBe(`/traces/${loginScenario.traces[1].traceId}`);
    expect(window.location.search).toBe(`?span=${SINGLE_SPAN_ID}`);
    expect(screen.getByRole('treeitem', { selected: true })).toHaveTextContent('POST /login/otp');
  });

  it('показывает ноль совпадений без навигации', async () => {
    const user = userEvent.setup();
    await renderSearchApp();
    await user.type(input(), 'ffffffffffffffff');
    await user.click(open());

    expect(await screen.findByText('Спан не найден в окне хранения.')).toBeInTheDocument();
    expect(window.location.pathname).toBe('/search');
  });

  it('при повторном uppercase span id перечисляет все совпадения', async () => {
    const user = userEvent.setup();
    await renderSearchApp();
    await user.type(input(), SHARED_SPAN_ID.toUpperCase());
    await user.click(open());

    expect(await screen.findByText('Найдено совпадений: 2')).toBeInTheDocument();
    expect(screen.getAllByRole('link', { name: /SecondFactorService.verify|RetrySecondFactor.verify/ })).toHaveLength(2);
    expect(window.location.pathname).toBe('/search');
  });

  it.each(['', 'abc', '0af7651916cd43dd8448eb211c8031', '0af7651916cd43dd8448eb211c80319c1', 'zzzzzzzzzzzzzzzz'])(
    'отклоняет «%s» без запроса trace/span API',
    async (value) => {
      const user = userEvent.setup();
      const lookupRequests: string[] = [];
      const listener = ({ request }: { request: Request }) => {
        const url = new URL(request.url);
        if (/\/api\/v2\/(spans|traces)\//.test(url.pathname)) lookupRequests.push(url.pathname);
      };
      server.events.on('request:start', listener);
      try {
        await renderSearchApp();
        if (value) await user.type(input(), value);
        await user.click(open());
        expect(await screen.findByText('Введите 32 hex-символа для трейса или 16 для спана')).toBeVisible();
        await waitFor(() => expect(lookupRequests).toEqual([]));
      } finally {
        server.events.removeListener('request:start', listener);
      }
    },
  );
});
