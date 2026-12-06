import { Link, NavLink, Outlet } from 'react-router-dom';
import { useAuth } from '../auth/AuthProvider';

export function AppLayout() {
  const { user, isAdmin, logout } = useAuth();
  return (
    <div className="app-shell">
      <a className="skip-link" href="#main-content">К основному содержимому</a>
      <header className="topbar">
        <Link to="/" className="brand">
          <span className="brand-mark" aria-hidden="true">T</span>
          <span><strong>TCS</strong><small>Trace Collector System</small></span>
        </Link>
        <nav aria-label="Основная навигация">
          <NavLink to="/" end>Аналитика</NavLink>
          <NavLink to="/search">Поиск</NavLink>
          <NavLink to="/important">Важное</NavLink>
          {isAdmin && <NavLink to="/settings">Настройки</NavLink>}
        </nav>
        <div className="account">
          <span title={user.profile.sub}>{user.profile.preferred_username ?? user.profile.sub}</span>
          <button type="button" className="button button-quiet" onClick={() => void logout()}>Выйти</button>
        </div>
      </header>
      <main id="main-content" className="main-content">
        <Outlet />
      </main>
      <footer className="footer">TCS v2 · данные ограничены окном хранения</footer>
    </div>
  );
}
