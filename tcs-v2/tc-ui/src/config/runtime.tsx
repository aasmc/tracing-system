import { createContext, useContext } from 'react';
import type { ReactNode } from 'react';

export interface RuntimeConfig {
  apiBaseUrl: string;
  oidcIssuer: string;
  oidcClientId: string;
}

const RuntimeConfigContext = createContext<RuntimeConfig | null>(null);

export async function loadRuntimeConfig(): Promise<RuntimeConfig> {
  const response = await fetch('/config.json', { cache: 'no-store' });
  if (!response.ok) {
    throw new Error(`Не удалось загрузить /config.json: HTTP ${response.status}`);
  }
  const value: unknown = await response.json();
  if (!value || typeof value !== 'object') {
    throw new Error('Файл /config.json должен содержать JSON-объект');
  }
  const config = value as Record<string, unknown>;
  if (
    typeof config.apiBaseUrl !== 'string' ||
    typeof config.oidcIssuer !== 'string' ||
    typeof config.oidcClientId !== 'string'
  ) {
    throw new Error('В /config.json нужны строки apiBaseUrl, oidcIssuer и oidcClientId');
  }
  return {
    apiBaseUrl: config.apiBaseUrl.replace(/\/$/, ''),
    oidcIssuer: config.oidcIssuer,
    oidcClientId: config.oidcClientId,
  };
}

export function RuntimeConfigProvider({ config, children }: { config: RuntimeConfig; children: ReactNode }) {
  return <RuntimeConfigContext.Provider value={config}>{children}</RuntimeConfigContext.Provider>;
}

export function useRuntimeConfig(): RuntimeConfig {
  const config = useContext(RuntimeConfigContext);
  if (!config) {
    throw new Error('RuntimeConfigProvider отсутствует');
  }
  return config;
}
