import { render, screen } from '@testing-library/react';
import { App } from '../../App';
import type { RuntimeConfig } from '../../config/runtime';

export const testConfig: RuntimeConfig = {
  apiBaseUrl: 'http://tcs.test',
  oidcIssuer: 'https://idp.test/realms/tcs',
  oidcClientId: 'tcs-ui-unit',
};

export function renderApp(path = '/') {
  window.history.replaceState(null, '', path);
  return render(<App config={testConfig} />);
}

export async function renderSearchApp() {
  const result = renderApp('/search');
  await screen.findByRole('heading', { name: 'Найдите цепочку вызовов' });
  return result;
}
