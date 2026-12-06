import { User, UserManager, WebStorageStateStore } from 'oidc-client-ts';
import type { UserManagerSettings } from 'oidc-client-ts';
import { createContext, useCallback, useContext, useEffect, useMemo, useState } from 'react';
import type { ReactNode } from 'react';
import { useRuntimeConfig } from '../config/runtime';

interface AuthContextValue {
  user: User;
  isAdmin: boolean;
  userManager: UserManager;
  login: () => Promise<void>;
  logout: () => Promise<void>;
}

const AuthContext = createContext<AuthContextValue | null>(null);

function hasAdminScope(user: User): boolean {
  let tokenScope: unknown;
  try {
    const payload = user.access_token.split('.')[1];
    if (payload) {
      tokenScope = JSON.parse(atob(payload.replaceAll('-', '+').replaceAll('_', '/')))?.scope;
    }
  } catch {
    tokenScope = undefined;
  }
  const scope = tokenScope ?? user.profile.scope ?? user.scope;
  return Array.isArray(scope)
    ? scope.includes('tcs.admin')
    : typeof scope === 'string' && scope.split(/\s+/).includes('tcs.admin');
}

function returnPath(user: User): string {
  const state = user.state as { returnTo?: unknown } | undefined;
  return typeof state?.returnTo === 'string' && state.returnTo.startsWith('/') ? state.returnTo : '/';
}

export function AuthProvider({ children }: { children: ReactNode }) {
  const config = useRuntimeConfig();
  const userManager = useMemo(() => {
    const settings: UserManagerSettings = {
      authority: config.oidcIssuer,
      client_id: config.oidcClientId,
      redirect_uri: `${window.location.origin}/auth/callback`,
      post_logout_redirect_uri: `${window.location.origin}/`,
      silent_redirect_uri: `${window.location.origin}/auth/silent-renew`,
      response_type: 'code',
      scope: 'openid profile tcs.read tcs.admin',
      automaticSilentRenew: true,
      userStore: new WebStorageStateStore({ store: window.sessionStorage }),
    };
    return new UserManager(settings);
  }, [config]);
  const [user, setUser] = useState<User | null>(null);
  const [busy, setBusy] = useState(true);
  const [error, setError] = useState<string | null>(null);

  const login = useCallback(async () => {
    setError(null);
    await userManager.signinRedirect({
      state: { returnTo: `${window.location.pathname}${window.location.search}` },
    });
  }, [userManager]);

  const logout = useCallback(async () => {
    await userManager.signoutRedirect();
  }, [userManager]);

  const reauthenticate = useCallback(async () => {
    try {
      await userManager.removeUser();
      setUser(null);
      await login();
    } catch (recoveryError) {
      setError(recoveryError instanceof Error ? recoveryError.message : 'Ошибка повторной аутентификации');
    }
  }, [login, userManager]);

  useEffect(() => {
    const userLoaded = (next: User) => {
      setUser(next);
      setError(null);
    };
    const userUnloaded = () => setUser(null);
    const silentRenewFailed = (renewError: Error) => setError(renewError.message);
    userManager.events.addUserLoaded(userLoaded);
    userManager.events.addUserUnloaded(userUnloaded);
    userManager.events.addSilentRenewError(silentRenewFailed);

    let active = true;
    const authenticate = async () => {
      try {
        if (window.location.pathname === '/auth/silent-renew') {
          await userManager.signinSilentCallback();
          return;
        }
        if (window.location.pathname === '/auth/callback') {
          const callbackUser = await userManager.signinRedirectCallback();
          window.history.replaceState(null, '', returnPath(callbackUser));
          if (active) setUser(callbackUser);
          return;
        }
        const existing = await userManager.getUser();
        if (existing && !existing.expired) {
          if (active) setUser(existing);
          return;
        }
        await login();
      } catch (authError) {
        if (active) setError(authError instanceof Error ? authError.message : 'Ошибка аутентификации');
      } finally {
        if (active) setBusy(false);
      }
    };
    void authenticate();
    return () => {
      active = false;
      userManager.events.removeUserLoaded(userLoaded);
      userManager.events.removeUserUnloaded(userUnloaded);
      userManager.events.removeSilentRenewError(silentRenewFailed);
    };
  }, [login, userManager]);

  if (window.location.pathname === '/auth/silent-renew') {
    return null;
  }
  if (user && error) {
    return (
      <main className="centered-state">
        <section className="auth-card" aria-labelledby="reauth-title">
          <p className="eyebrow">Trace Collector System</p>
          <h1 id="reauth-title">Требуется повторная аутентификация</h1>
          <div role="alert" className="notice notice-error">{error}</div>
          <p>Сеанс не удалось обновить. Повторный вход очистит устаревшие токены и вернет вас на текущую страницу.</p>
          <button className="button button-primary" type="button" onClick={() => void reauthenticate()}>
            Повторить вход
          </button>
        </section>
      </main>
    );
  }
  if (busy && !error) {
    return (
      <main className="centered-state" aria-live="polite">
        <div className="spinner" aria-hidden="true" />
        <p>Проверяем сеанс…</p>
      </main>
    );
  }
  if (!user) {
    return (
      <main className="centered-state">
        <section className="auth-card" aria-labelledby="auth-title">
          <p className="eyebrow">Trace Collector System</p>
          <h1 id="auth-title">Требуется вход</h1>
          {error && <div role="alert" className="notice notice-error">{error}</div>}
          <p>Войдите через корпоративного провайдера идентификации.</p>
          <button className="button button-primary" type="button" onClick={() => void login()}>
            Войти
          </button>
        </section>
      </main>
    );
  }

  return (
    <AuthContext.Provider value={{ user, isAdmin: hasAdminScope(user), userManager, login, logout }}>
      {children}
    </AuthContext.Provider>
  );
}

export function useAuth(): AuthContextValue {
  const value = useContext(AuthContext);
  if (!value) {
    throw new Error('AuthProvider отсутствует');
  }
  return value;
}
