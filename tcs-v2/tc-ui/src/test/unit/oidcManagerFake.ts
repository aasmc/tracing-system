import type { User, UserManagerSettings } from 'oidc-client-ts';
import { vi } from 'vitest';

export interface RedirectCall {
  state?: { returnTo?: string };
}

export function fakeUser(accessToken = 'unit-token', state?: unknown, scope = 'openid profile tcs.read'): User {
  return {
    access_token: accessToken,
    token_type: 'Bearer',
    profile: { sub: 'unit-user', preferred_username: 'unit.user', scope },
    scope,
    state,
    expired: false,
  } as unknown as User;
}

class FakeEvents {
  private userLoaded = new Set<(user: User) => void>();
  private userUnloaded = new Set<() => void>();
  private silentRenewErrors = new Set<(error: Error) => void>();

  addUserLoaded(listener: (user: User) => void) { this.userLoaded.add(listener); }
  removeUserLoaded(listener: (user: User) => void) { this.userLoaded.delete(listener); }
  addUserUnloaded(listener: () => void) { this.userUnloaded.add(listener); }
  removeUserUnloaded(listener: () => void) { this.userUnloaded.delete(listener); }
  addSilentRenewError(listener: (error: Error) => void) { this.silentRenewErrors.add(listener); }
  removeSilentRenewError(listener: (error: Error) => void) { this.silentRenewErrors.delete(listener); }
  emitUserLoaded(value: User) { this.userLoaded.forEach((listener) => listener(value)); }
  emitUserUnloaded() { this.userUnloaded.forEach((listener) => listener()); }
  emitSilentRenewError(error: Error) { this.silentRenewErrors.forEach((listener) => listener(error)); }
}

export class FakeUserManager {
  readonly events = new FakeEvents();
  readonly settings: UserManagerSettings;

  constructor(settings: UserManagerSettings) {
    this.settings = settings;
    oidcController.instances.push(this);
  }

  getUser = vi.fn(async () => oidcController.currentUser);
  signinRedirect = vi.fn(async (options: RedirectCall) => {
    oidcController.redirects.push(options);
  });
  signinRedirectCallback = vi.fn(async () => {
    if (oidcController.callbackFailure) throw oidcController.callbackFailure;
    const callbackUser = oidcController.callbackUser;
    if (!callbackUser) throw new Error('Callback user is not configured');
    oidcController.currentUser = callbackUser;
    this.events.emitUserLoaded(callbackUser);
    return callbackUser;
  });
  signinSilentCallback = vi.fn(async () => {
    if (oidcController.silentFailure) throw oidcController.silentFailure;
    const renewed = fakeUser('renewed-token');
    oidcController.currentUser = renewed;
    this.events.emitUserLoaded(renewed);
    return renewed;
  });
  removeUser = vi.fn(async () => {
    oidcController.currentUser = null;
    this.events.emitUserUnloaded();
  });
  signoutRedirect = vi.fn(async () => {
    oidcController.currentUser = null;
    this.events.emitUserUnloaded();
  });
}

export const oidcController = {
  currentUser: fakeUser() as User | null,
  callbackUser: fakeUser('callback-token', { returnTo: '/' }) as User | null,
  callbackFailure: null as Error | null,
  silentFailure: null as Error | null,
  redirects: [] as RedirectCall[],
  instances: [] as FakeUserManager[],
  reset() {
    this.currentUser = fakeUser();
    this.callbackUser = fakeUser('callback-token', { returnTo: '/' });
    this.callbackFailure = null;
    this.silentFailure = null;
    this.redirects = [];
    this.instances = [];
  },
  latest(): FakeUserManager {
    const manager = this.instances.at(-1);
    if (!manager) throw new Error('UserManager was not constructed');
    return manager;
  },
};
