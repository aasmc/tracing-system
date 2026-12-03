import { useId } from 'react';
import { ApiError } from '../api/client';
import { useAuth } from '../auth/AuthProvider';

export function ErrorNotice({ error, title = 'Не удалось загрузить данные' }: { error: unknown; title?: string }) {
  const { login } = useAuth();
  const titleId = `error-title-${useId()}`;
  const apiError = error instanceof ApiError ? error : undefined;
  const message = error instanceof Error ? error.message : 'Неизвестная ошибка';

  if (apiError?.status === 403) {
    return (
      <section className="notice notice-error" role="alert" aria-labelledby={titleId}>
        <strong id={titleId}>Недостаточно прав</strong>
        <p>Сеанс действителен, но токен не содержит необходимую область доступа.</p>
        <p className="technical">{apiError.code ?? message}</p>
        <button type="button" className="button button-secondary" onClick={() => void login()}>
          Войти под другой учётной записью
        </button>
      </section>
    );
  }

  if (apiError?.status === 503) {
    return (
      <section className="notice notice-warning" role="alert" aria-labelledby={titleId}>
        <strong id={titleId}>Запрос занял слишком много времени</strong>
        <p>Добавьте критерий или сузьте временной диапазон, затем повторите запрос.</p>
        <p className="technical">{apiError.code ?? message}</p>
      </section>
    );
  }

  return (
    <div className="notice notice-error" role="alert">
      <strong>{title}</strong>
      <p>{message}</p>
      {apiError?.code && <p className="technical">Код: {apiError.code} · HTTP {apiError.status}</p>}
    </div>
  );
}

export function LoadingState({ children = 'Загружаем данные…' }: { children?: React.ReactNode }) {
  return <div className="loading-state" role="status"><span className="spinner" aria-hidden="true" />{children}</div>;
}
