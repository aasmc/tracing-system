import { useAuth } from '../auth/AuthProvider';
import { ImportantRuleSettings } from '../components/ImportantRuleSettings';
import { WidgetSettings } from '../components/WidgetSettings';

export function SettingsPage() {
  const { isAdmin } = useAuth();
  if (!isAdmin) {
    return (
      <section className="panel" aria-labelledby="settings-denied-title">
        <p className="eyebrow">Только для администратора</p>
        <h1 id="settings-denied-title">Недостаточно прав</h1>
        <p role="alert">У текущего пользователя нет области tcs.admin. Чтение доступно, изменение глобальных настроек запрещено.</p>
      </section>
    );
  }
  return (
    <div className="page-stack">
      <header className="page-header">
        <p className="eyebrow">Глобальная конфигурация стенда</p>
        <h1>Настройки</h1>
        <p>Изменения применяются ко всем пользователям. Права tcs.admin проверяются также сервером.</p>
      </header>
      <WidgetSettings />
      <ImportantRuleSettings />
    </div>
  );
}
