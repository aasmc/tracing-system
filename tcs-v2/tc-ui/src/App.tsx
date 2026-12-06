import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { useState } from 'react';
import { BrowserRouter, Route, Routes } from 'react-router-dom';
import { ApiProvider } from './api/client';
import { AuthProvider } from './auth/AuthProvider';
import { AppLayout } from './components/AppLayout';
import { RuntimeConfigProvider } from './config/runtime';
import type { RuntimeConfig } from './config/runtime';
import { AnalyticsPage } from './pages/AnalyticsPage';
import { ImportantPage } from './pages/ImportantPage';
import { OperationPage } from './pages/OperationPage';
import { SearchPage } from './pages/SearchPage';
import { SettingsPage } from './pages/SettingsPage';
import { TracePage } from './pages/TracePage';

export function App({ config }: { config: RuntimeConfig }) {
  const [queryClient] = useState(() => new QueryClient({
    defaultOptions: {
      queries: {
        staleTime: 15_000,
        retry: false,
        refetchOnWindowFocus: false,
      },
    },
  }));

  return (
    <RuntimeConfigProvider config={config}>
      <AuthProvider>
        <ApiProvider>
          <QueryClientProvider client={queryClient}>
            <BrowserRouter>
              <Routes>
                <Route element={<AppLayout />}>
                  <Route index element={<AnalyticsPage />} />
                  <Route path="search" element={<SearchPage />} />
                  <Route path="settings" element={<SettingsPage />} />
                  <Route path="important" element={<ImportantPage />} />
                  <Route path="traces/:traceId" element={<TracePage />} />
                  <Route path="operations/:definition" element={<OperationPage />} />
                  <Route path="*" element={<NotFound />} />
                </Route>
              </Routes>
            </BrowserRouter>
          </QueryClientProvider>
        </ApiProvider>
      </AuthProvider>
    </RuntimeConfigProvider>
  );
}

function NotFound() {
  return (
    <section className="panel">
      <p className="eyebrow">404</p>
      <h1>Страница не найдена</h1>
      <a className="button button-primary" href="/">Перейти к аналитике</a>
    </section>
  );
}
