import { ApiError } from '../api/client';
import { ErrorNotice } from './ErrorNotice';

export function SettingsMutationError({ error, onReload }: { error: unknown; onReload: () => Promise<void> }) {
  if (error instanceof ApiError && error.status === 409) {
    return (
      <div className="notice notice-warning" role="alert">
        <strong>Настройки уже изменены другим администратором</strong>
        <p>Ваша версия устарела. Загрузите актуальную версию и повторите изменение.</p>
        <button type="button" className="button button-secondary" onClick={() => void onReload()}>
          Загрузить актуальную версию
        </button>
      </div>
    );
  }
  return <ErrorNotice error={error} title="Изменение не сохранено" />;
}
