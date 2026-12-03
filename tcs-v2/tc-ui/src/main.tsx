import { createRoot } from 'react-dom/client';
import { App } from './App';
import { loadRuntimeConfig } from './config/runtime';
import './styles.css';

const root = createRoot(document.getElementById('root')!);

try {
  const config = await loadRuntimeConfig();
  root.render(<App config={config} />);
} catch (error) {
  root.render(
    <main className="centered-state">
      <section className="auth-card" aria-labelledby="config-error-title">
        <h1 id="config-error-title">Ошибка конфигурации</h1>
        <div role="alert" className="notice notice-error">
          {error instanceof Error ? error.message : 'Не удалось загрузить конфигурацию'}
        </div>
      </section>
    </main>,
  );
}
