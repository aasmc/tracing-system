import { createRoot } from 'react-dom/client';
import { App } from '../../App';
import { loadRuntimeConfig } from '../../config/runtime';
import '../../styles.css';
import { worker } from '../msw/browser';

await worker.start({
  onUnhandledRequest: 'error',
  serviceWorker: { url: '/mockServiceWorker.js' },
});
const config = await loadRuntimeConfig();
const storageKey = `oidc.user:${config.oidcIssuer}:${config.oidcClientId}`;
if (!window.sessionStorage.getItem(storageKey)) {
  const now = Math.floor(Date.now() / 1000);
  window.sessionStorage.setItem(storageKey, JSON.stringify({
    access_token: 'e2e-token',
    token_type: 'Bearer',
    scope: 'openid profile tcs.read',
    expires_at: now + 3600,
    profile: {
      sub: 'e2e-user',
      preferred_username: 'e2e.user',
      iss: config.oidcIssuer,
      aud: config.oidcClientId,
      exp: now + 3600,
      iat: now,
    },
  }));
}
const requestedPath = new URLSearchParams(window.location.search).get('__path');
if (requestedPath?.startsWith('/')) window.history.replaceState(null, '', requestedPath);
createRoot(document.getElementById('root')!).render(<App config={config} />);
