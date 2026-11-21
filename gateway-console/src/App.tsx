// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
import { useEffect, useMemo, useState } from 'react';
import { Api, GATEWAY_URL } from './api';
import { has, readSession, ROLE, type Session } from './auth';
import { beginLogin, completeLogin, oidcConfigFromEnv, parseCallback, type OidcConfig } from './oidc';
import { AuditPage } from './pages/AuditPage';
import { BudgetPage } from './pages/BudgetPage';
import { ReviewPage } from './pages/ReviewPage';
import { LedgerPage } from './pages/LedgerPage';
import { LivePage } from './pages/LivePage';
import { PromptPage } from './pages/PromptPage';
import { UsagePage } from './pages/UsagePage';

type Tab = 'usage' | 'ledger' | 'live' | 'budgets' | 'prompts' | 'audit' | 'review';

const OIDC: OidcConfig | null = oidcConfigFromEnv();

/** Which screens a session is offered. The gateway enforces the same rule on every request regardless. */
export function tabsFor(s: Session): Tab[] {
  const tabs: Tab[] = [];
  if (has(s, ROLE.consumer, ROLE.operator)) tabs.push('usage', 'ledger', 'live');
  if (has(s, ROLE.operator)) tabs.push('budgets');
  if (has(s, ROLE.promptOwner, ROLE.promptAdmin)) tabs.push('prompts');
  if (has(s, ROLE.auditor)) tabs.push('audit');
  if (has(s, ROLE.reviewer, ROLE.auditor)) tabs.push('review');
  return tabs;
}

function SignIn({ onSession, initialError }: { onSession: (s: Session) => void; initialError: string | null }) {
  const [raw, setRaw] = useState('');
  const [error, setError] = useState<string | null>(initialError);
  return (
    <section className="signin">
      <h2>Sign in</h2>
      {OIDC && (
        <div>
          <button data-testid="signin-sso" onClick={() => {
            beginLogin(OIDC).then((url) => window.location.assign(url), (e: Error) => setError(e.message));
          }}>Sign in with the identity provider</button>
          <p className="muted">Or, for local development:</p>
        </div>
      )}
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
  const [ssoError, setSsoError] = useState<string | null>(null);
  const api = useMemo(() => (session ? new Api(session.token) : null), [session]);

  // Returning from the identity provider: exchange the code, then drop it from the address bar.
  useEffect(() => {
    if (!OIDC) return;
    const callback = parseCallback(window.location.href);
    if (!callback) return;
    window.history.replaceState(null, '', window.location.pathname);
    if ('error' in callback) {
      setSsoError(`The identity provider refused the sign-in: ${callback.error}`);
      return;
    }
    completeLogin(OIDC, callback).then((token) => {
      const s = readSession(token);
      setSession(s);
      setTab(tabsFor(s)[0] ?? null);
    }, (e: Error) => setSsoError(e.message));
  }, []);

  if (!session || !api) {
    return (
      <main>
        <header><h1>ai-gateway console</h1></header>
        <SignIn initialError={ssoError} key={ssoError ?? ''} onSession={(s) => {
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
      {tab === 'audit' && <AuditPage api={api} />}
      {tab === 'review' && <ReviewPage api={api} canDecide={has(session, ROLE.reviewer)} />}
    </main>
  );
}
