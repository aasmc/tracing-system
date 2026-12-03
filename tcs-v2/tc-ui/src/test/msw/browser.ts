import { http, HttpResponse } from 'msw';
import { setupWorker } from 'msw/browser';
import { handlers } from './handlers';

export const worker = setupWorker(
  http.get('*/config.json', () => HttpResponse.json({
    apiBaseUrl: '',
    oidcIssuer: 'https://idp.test/realms/tcs',
    oidcClientId: 'tcs-ui-e2e',
  })),
  ...handlers,
);
