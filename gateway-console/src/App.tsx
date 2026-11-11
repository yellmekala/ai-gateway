import { useMemo, useState } from 'react';
import { Api, GATEWAY_URL } from './api';
import { has, readSession, ROLE, type Session } from './auth';
import { BudgetPage } from './pages/BudgetPage';
import { LedgerPage } from './pages/LedgerPage';
import { LivePage } from './pages/LivePage';
import { PromptPage } from './pages/PromptPage';
import { UsagePage } from './pages/UsagePage';

type Tab = 'usage' | 'ledger' | 'live' | 'budgets' | 'prompts';

/** Which screens a session is offered. The gateway enforces the same rule on every request regardless. */
export function tabsFor(s: Session): Tab[] {
  const tabs: Tab[] = [];
  if (has(s, ROLE.consumer, ROLE.operator)) tabs.push('usage', 'ledger', 'live');
  if (has(s, ROLE.operator)) tabs.push('budgets');
  if (has(s, ROLE.promptOwner, ROLE.promptAdmin)) tabs.push('prompts');
  return tabs;
}

function SignIn({ onSession }: { onSession: (s: Session) => void }) {
  const [raw, setRaw] = useState('');
  const [error, setError] = useState<string | null>(null);
  return (
    <section className="signin">
      <h2>Sign in</h2>
      <p className="muted">Paste a bearer token issued for this gateway ({GATEWAY_URL}). Locally: <code>scripts/dev-token.sh &lt;tenant&gt; &lt;ROLES&gt;</code>. It is kept in this tab's memory only.</p>
      <textarea rows={5} value={raw} onChange={(e) => setRaw(e.target.value)} placeholder="eyJhbGciOi..." data-testid="token" />
      <div><button data-testid="signin" onClick={() => {
        try {
          onSession(readSession(raw));
        } catch (e) {
          setError((e as Error).message);
        }
      }}>Sign in</button></div>
      {error && <div className="error" role="alert">{error}</div>}
    </section>
  );
}

export function App() {
  const [session, setSession] = useState<Session | null>(null);
  const [tab, setTab] = useState<Tab | null>(null);
  const api = useMemo(() => (session ? new Api(session.token) : null), [session]);

  if (!session || !api) {
    return (
      <main>
        <header><h1>ai-gateway console</h1></header>
        <SignIn onSession={(s) => {
          setSession(s);
          setTab(tabsFor(s)[0] ?? null);
        }} />
      </main>
    );
  }
  const tabs = tabsFor(session);
  return (
    <main>
      <header>
        <h1>ai-gateway console</h1>
        <nav>{tabs.map((t) => (
          <button key={t} className={t === tab ? 'active' : ''} onClick={() => setTab(t)} data-testid={`tab-${t}`}>{t}</button>
        ))}</nav>
        <div className="who" data-testid="who">
          {session.subject} · tenant <strong>{session.tenantId}</strong> · {session.roles.join(', ')}
          <button onClick={() => setSession(null)}>Sign out</button>
        </div>
      </header>
      {tabs.length === 0 && <p className="error">This token has no role the console can use.</p>}
      {tab === 'usage' && <UsagePage api={api} />}
      {tab === 'ledger' && <LedgerPage api={api} />}
      {tab === 'live' && <LivePage api={api} />}
      {tab === 'budgets' && <BudgetPage api={api} defaultTenant={session.tenantId} />}
      {tab === 'prompts' && <PromptPage api={api} />}
    </main>
  );
}
