import '@testing-library/jest-dom/vitest';
import { cleanup } from '@testing-library/react';
import { afterAll, afterEach, beforeAll, beforeEach, vi } from 'vitest';
import { server } from '../msw/server';
import { resetAnalyticsModel } from '../msw/analytics';
import { oidcController } from './oidcManagerFake';

vi.mock('oidc-client-ts', async (importOriginal) => {
  const actual = await importOriginal<typeof import('oidc-client-ts')>();
  const { FakeUserManager } = await import('./oidcManagerFake');
  return { ...actual, UserManager: FakeUserManager };
});

beforeAll(() => server.listen({ onUnhandledRequest: 'error' }));
beforeEach(() => {
  oidcController.reset();
  resetAnalyticsModel();
  window.sessionStorage.clear();
});
afterEach(() => {
  cleanup();
  server.resetHandlers();
  window.history.replaceState(null, '', '/');
});
afterAll(() => server.close());

if (typeof HTMLDialogElement !== 'undefined' && !HTMLDialogElement.prototype.showModal) {
  const focusBeforeOpen = new WeakMap<HTMLDialogElement, HTMLElement>();
  let lastTrigger: HTMLElement | null = null;
  document.addEventListener('pointerdown', (event) => {
    if (event.target instanceof HTMLElement && !event.target.closest('dialog')) lastTrigger = event.target;
  });
  HTMLDialogElement.prototype.showModal = function showModal() {
    const active = document.activeElement;
    const trigger = active instanceof HTMLElement && !this.contains(active) ? active : lastTrigger;
    if (trigger) focusBeforeOpen.set(this, trigger);
    this.setAttribute('open', '');
    const close = this.querySelector<HTMLElement>('[autofocus]');
    (close ?? this).focus();
  };
  HTMLDialogElement.prototype.close = function close() {
    this.removeAttribute('open');
    focusBeforeOpen.get(this)?.focus();
    this.dispatchEvent(new Event('close'));
  };
}
