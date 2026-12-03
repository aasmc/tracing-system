import { useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { useApi } from '../api/client';
import type { SpanMatches } from '../api/client';
import { formatInstant } from '../utils/format';
import { ErrorNotice } from './ErrorNotice';

export function IdSearchBox() {
  const api = useApi();
  const navigate = useNavigate();
  const [id, setId] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [validation, setValidation] = useState<string | null>(null);
  const [matches, setMatches] = useState<SpanMatches | null>(null);

  const submit = async (event: React.FormEvent) => {
    event.preventDefault();
    const normalized = id.trim();
    setError(null);
    setValidation(null);
    setMatches(null);
    if (/^[0-9a-f]{32}$/i.test(normalized)) {
      void navigate(`/traces/${normalized}`);
      return;
    }
    if (!/^[0-9a-f]{16}$/i.test(normalized)) {
      setValidation('Введите 32 hex-символа для трейса или 16 для спана');
      return;
    }
    setBusy(true);
    try {
      const result = await api.span(normalized);
      if (result.matches?.length === 1) {
        const match = result.matches[0];
        void navigate(`/traces/${match.traceId}?span=${result.spanId ?? normalized}`);
      } else {
        setMatches(result);
      }
    } catch (lookupError) {
      setError(lookupError);
    } finally {
      setBusy(false);
    }
  };

  return (
    <section className="panel" aria-labelledby="id-search-title">
      <div className="section-heading">
        <div>
          <p className="eyebrow">Точный переход</p>
          <h2 id="id-search-title">Поиск по идентификатору</h2>
        </div>
        <span className="technical-label">32 hex → trace · 16 hex → span</span>
      </div>
      <form onSubmit={(event) => void submit(event)} className="id-search-form">
        <label htmlFor="trace-or-span-id">ID трейса или спана</label>
        <div className="input-action-row">
          <input
            id="trace-or-span-id"
            name="id"
            value={id}
            onChange={(event) => setId(event.target.value)}
            placeholder="4bf92f3577b34da6a3ce929d0e0e4736"
            spellCheck={false}
            autoComplete="off"
            aria-describedby={validation ? 'id-search-error' : 'id-search-hint'}
          />
          <button className="button button-primary" type="submit" disabled={busy}>
            {busy ? 'Ищем…' : 'Открыть'}
          </button>
        </div>
        <p id="id-search-hint" className="field-hint">Один спан откроется сразу; при повторном ID будут показаны все совпадения.</p>
        {validation && <p id="id-search-error" className="field-error" role="alert">{validation}</p>}
      </form>
      {error !== null && <ErrorNotice error={error} title="Не удалось найти спан" />}
      {matches && (
        <div className="lookup-result" aria-live="polite">
          {matches.matches?.length ? (
            <>
              <h3>Найдено совпадений: {matches.matches.length}</h3>
              <ul className="match-list">
                {matches.matches.map((match) => (
                  <li key={`${match.traceId}-${match.start}`}>
                    <Link to={`/traces/${match.traceId}?span=${matches.spanId ?? id.trim()}`}>
                      <strong>{match.spanName}</strong>
                      <span>{match.serviceName} · {formatInstant(match.start)}</span>
                      <code>{match.traceId}</code>
                    </Link>
                  </li>
                ))}
              </ul>
            </>
          ) : (
            <p role="status">Спан не найден в окне хранения.</p>
          )}
        </div>
      )}
    </section>
  );
}
