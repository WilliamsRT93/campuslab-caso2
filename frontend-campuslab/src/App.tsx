import { useEffect, useState } from 'react';
import { useMsal, useIsAuthenticated } from '@azure/msal-react';
import { InteractionStatus } from '@azure/msal-browser';
import { loginRequest } from './authConfig';
import { api } from './api';
import type { Identidad } from './api';
import {
  clearCognitoToken,
  exchangeCodeForToken,
  getCognitoToken,
  loginDirectoConCredenciales,
  loginWithCognito,
  logoutFromCognito,
} from './cognito';
import { ProductosPanel } from './components/ProductosPanel';
import { ReservasPanel } from './components/ReservasPanel';
import { MensajeriaPanel } from './components/MensajeriaPanel';
import { ReportesPanel } from './components/ReportesPanel';
import './App.css';

type Tab = 'productos' | 'reservas' | 'mensajeria' | 'reportes';

// React (modo desarrollo) ejecuta los efectos dos veces; un codigo de Cognito solo se puede canjear una vez.
let codigoCanjeado: string | null = null;

export default function App() {
  const { instance, accounts, inProgress } = useMsal();
  const isAuthenticated = useIsAuthenticated();
  const cuenta = accounts[0];

  const [cognitoToken, setCognitoToken] = useState<string | null>(getCognitoToken());
  const [identidad, setIdentidad] = useState<Identidad | null>(null);
  const [tab, setTab] = useState<Tab>('productos');
  const [error, setError] = useState<string | null>(null);
  const [mostrarLoginDirecto, setMostrarLoginDirecto] = useState(false);
  const [usuarioDirecto, setUsuarioDirecto] = useState('');
  const [passwordDirecto, setPasswordDirecto] = useState('');
  const [entrandoDirecto, setEntrandoDirecto] = useState(false);
  const [errorLoginDirecto, setErrorLoginDirecto] = useState<string | null>(null);

  // Procesa el retorno de Cognito (Authorization Code + PKCE) en /cognito-callback.
  useEffect(() => {
    const params = new URLSearchParams(window.location.search);
    const code = params.get('code');
    const err = params.get('error_description') || params.get('error');
    if (window.location.pathname !== '/cognito-callback') return;

    if (err) {
      setError(`Cognito rechazo el login: ${err}`);
      window.history.replaceState({}, document.title, '/');
      return;
    }
    if (code) {
      if (codigoCanjeado === code) return;
      codigoCanjeado = code;
      exchangeCodeForToken(code)
        .then((token) => {
          setCognitoToken(token);
          window.history.replaceState({}, document.title, '/');
        })
        .catch((e: Error) => {
          setError(e.message);
          window.history.replaceState({}, document.title, '/');
        });
    }
  }, []);

  // Carga la identidad/roles desde el BFF cuando ya hay token de Cognito.
  useEffect(() => {
    if (!cognitoToken) return;
    api
      .me()
      .then(setIdentidad)
      .catch((e: Error) => setError(e.message));
  }, [cognitoToken]);

  const loginMicrosoft = () => {
    if (inProgress === InteractionStatus.None) {
      instance.loginRedirect(loginRequest).catch((e) => console.error(e));
    }
  };

  const logoutTodo = () => {
    clearCognitoToken();
    if (getCognitoToken() === null) {
      // Cierra tambien la sesion de Microsoft.
      instance.logoutRedirect({ postLogoutRedirectUri: '/' }).catch((e) => console.error(e));
    }
  };

  const cerrarCognito = () => logoutFromCognito();

  const entrarDirecto = async () => {
    setErrorLoginDirecto(null);
    setEntrandoDirecto(true);
    try {
      const token = await loginDirectoConCredenciales(usuarioDirecto.trim(), passwordDirecto);
      setCognitoToken(token);
    } catch (e) {
      setErrorLoginDirecto((e as Error).message);
    } finally {
      setEntrandoDirecto(false);
    }
  };

  // --- Pantalla 1: login con Microsoft (MSAL) o con usuario/contraseña directo ---
  if (!isAuthenticated && !cognitoToken) {
    return (
      <main className="shell">
        <div className="card login-card">
          <p className="kicker">CampusLab · Red de laboratorios académicos</p>
          <h1>Reserva de laboratorios y equipos</h1>
          <p className="intro">
            Plataforma para solicitar, aprobar y hacer seguimiento del uso de laboratorios y equipos
            entre instituciones de la red. Inicia sesion con tu cuenta institucional de Microsoft o con
            tu usuario y contraseña de CampusLab para acceder.
          </p>

          {!mostrarLoginDirecto && (
            <>
              <button className="btn" onClick={loginMicrosoft} disabled={inProgress !== InteractionStatus.None}>
                {inProgress !== InteractionStatus.None ? 'Iniciando...' : 'Iniciar sesion con Microsoft'}
              </button>
              <button className="btn btn-ghost" onClick={() => setMostrarLoginDirecto(true)}>
                Entrar con usuario y contraseña
              </button>
            </>
          )}

          {mostrarLoginDirecto && (
            <form
              className="login-directo"
              onSubmit={(e) => {
                e.preventDefault();
                void entrarDirecto();
              }}
            >
              <label>
                Usuario
                <input
                  type="text"
                  value={usuarioDirecto}
                  disabled={entrandoDirecto}
                  autoFocus
                  onChange={(e) => setUsuarioDirecto(e.target.value)}
                />
              </label>
              <label>
                Contraseña
                <input
                  type="password"
                  value={passwordDirecto}
                  disabled={entrandoDirecto}
                  onChange={(e) => setPasswordDirecto(e.target.value)}
                />
              </label>
              {errorLoginDirecto && <p className="error">{errorLoginDirecto}</p>}
              <button className="btn" type="submit" disabled={entrandoDirecto || !usuarioDirecto || !passwordDirecto}>
                {entrandoDirecto ? 'Entrando...' : 'Entrar'}
              </button>
              <button
                className="btn btn-ghost"
                type="button"
                disabled={entrandoDirecto}
                onClick={() => {
                  setMostrarLoginDirecto(false);
                  setErrorLoginDirecto(null);
                }}
              >
                Volver
              </button>
            </form>
          )}
        </div>
      </main>
    );
  }

  // --- Pantalla 2: obtener token de la API via Cognito (federado a Microsoft) ---
  if (!cognitoToken) {
    return (
      <main className="shell">
        <div className="card login-card">
          <p className="kicker">Paso 2 · Autorizacion de la API</p>
          <h1>Conectar con la API</h1>
          <p className="intro">
            Sesion de Microsoft activa como <strong>{cuenta?.name || cuenta?.username}</strong>.
            Ahora obtendremos un token de Amazon Cognito (federado con Entra ID) para consumir el
            API Gateway.
          </p>
          <button className="btn" onClick={() => void loginWithCognito()}>
            Autorizar y entrar a CampusLab
          </button>
          <button className="btn btn-ghost" onClick={logoutTodo}>
            Cerrar sesion de Microsoft
          </button>
          {error && <p className="error">{error}</p>}
        </div>
      </main>
    );
  }

  // --- Pantalla 3: aplicacion con CRUD ---
  return (
    <main className="shell">
      <header className="topbar">
        <div>
          <p className="kicker">CampusLab</p>
          <h1>Consola de operaciones</h1>
        </div>
        <div className="user-box">
          <div className="user-meta">
            <strong>{cuenta?.name || identidad?.username}</strong>
            <span className={`role-tag ${identidad?.isAdmin ? 'is-admin' : ''}`}>
              {identidad?.isAdmin
                ? 'Admin'
                : identidad?.roles?.includes('ROLE_OPERADOR')
                  ? 'Operador'
                  : 'Usuario'}
            </span>
          </div>
          <button className="btn btn-ghost" onClick={cerrarCognito}>Cerrar sesion</button>
        </div>
      </header>

      <nav className="tabs">
        <button className={tab === 'productos' ? 'active' : ''} onClick={() => setTab('productos')}>
          🔬 Catálogo (equipos)
        </button>
        <button className={tab === 'reservas' ? 'active' : ''} onClick={() => setTab('reservas')}>
          📅 Reservas
        </button>
        {identidad?.isAdmin && (
          <button className={tab === 'mensajeria' ? 'active' : ''} onClick={() => setTab('mensajeria')}>
            📨 Mensajería (demo DLQ)
          </button>
        )}
        {identidad?.isAdmin && (
          <button className={tab === 'reportes' ? 'active' : ''} onClick={() => setTab('reportes')}>
            📊 Reportes / Auditoría
          </button>
        )}
      </nav>

      {error && <p className="error">{error}</p>}

      {tab === 'productos' && <ProductosPanel isAdmin={identidad?.isAdmin ?? false} />}
      {tab === 'reservas' && <ReservasPanel isAdmin={identidad?.isAdmin ?? false} />}
      {tab === 'mensajeria' && identidad?.isAdmin && <MensajeriaPanel />}
      {tab === 'reportes' && identidad?.isAdmin && <ReportesPanel />}

      <footer className="pie-academico">
        CampusLab · Red de laboratorios académicos · Desarrollo Cloud Native I (DSY1107)
      </footer>
    </main>
  );
}
