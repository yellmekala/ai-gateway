// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
import { useEffect, useState } from 'react';
import type { Api, EvalRun, Promotion, PromptSummary, VersionSummary } from '../api';
import { ErrorBox } from '../ErrorBox';

const SAMPLE_CASES = JSON.stringify(
  [{ caseKey: 'c1', variables: { account: 'ACC-1' }, assertion: { type: 'MAX_LENGTH', number: 400 } }],
  null,
  2,
);

/**
 * Plan 9.3: the prompt lifecycle through the protected API. Register a version (never edit one), register an
 * evaluation dataset, evaluate a version, promote it with the passing run. The gateway checks the run's checksum
 * against the version; the console only passes along what the gateway returned.
 */
export function PromptPage({ api }: { api: Api }) {
  const [prompts, setPrompts] = useState<PromptSummary[]>([]);
  const [selected, setSelected] = useState<string | null>(null);
  const [versions, setVersions] = useState<VersionSummary[]>([]);
  const [runs, setRuns] = useState<Record<number, EvalRun[]>>({});
  const [datasets, setDatasets] = useState<number[]>([]);
  const [detail, setDetail] = useState<Record<string, unknown> | null>(null);
  const [error, setError] = useState<unknown>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [draft, setDraft] = useState({ promptId: '', systemPrompt: '', userTemplate: 'Summarise account {{account}} in one sentence.' });
  const [datasetJson, setDatasetJson] = useState(SAMPLE_CASES);
  const [datasetVersion, setDatasetVersion] = useState('1');
  const [taskClass, setTaskClass] = useState('SUMMARY');

  const run = async (fn: () => Promise<void>) => {
    setError(null);
    setNotice(null);
    setBusy(true);
    try {
      await fn();
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  };

  // Plain loaders: they do not clear the notice, so "Registered v2" survives the reload that follows it.
  const fetchList = async () => setPrompts(await api.get<PromptSummary[]>('/api/v1/prompts'));
  const fetchPrompt = async (promptId: string) => {
      setSelected(promptId);
      setDetail(null);
      const p = encodeURIComponent(promptId);
      const vs = await api.get<VersionSummary[]>(`/api/v1/prompts/${p}/versions`);
      setVersions(vs);
      setDatasets(await api.get<number[]>(`/api/v1/prompts/${p}/eval-datasets`));
      const all: Record<number, EvalRun[]> = {};
      for (const v of vs) all[v.version] = await api.get<EvalRun[]>(`/api/v1/prompts/${p}/versions/${v.version}/eval-runs`);
      setRuns(all);
  };
  const loadList = () => run(fetchList);
  const open = (promptId: string) => run(() => fetchPrompt(promptId));

  useEffect(() => {
    void loadList();
  }, [api]);

  const register = () =>
    run(async () => {
      const created = await api.request<VersionSummary>('POST', '/api/v1/prompts', {
        promptId: draft.promptId,
        systemPrompt: draft.systemPrompt || null,
        userTemplate: draft.userTemplate,
        variables: [{ name: 'account', type: 'STRING', required: true, maxLength: 40 }],
      });
      setNotice(`Registered ${created.promptId} v${created.version} (${created.status}).`);
      await fetchList();
      await fetchPrompt(created.promptId);
    });

  const putDataset = () =>
    run(async () => {
      if (!selected) return;
      const cases = JSON.parse(datasetJson) as unknown;
      await api.request('PUT', `/api/v1/prompts/${encodeURIComponent(selected)}/eval-datasets/${Number(datasetVersion)}`, { cases });
      setNotice(`Dataset v${datasetVersion} registered.`);
      await fetchPrompt(selected);
    });

  const evaluate = (version: number) =>
    run(async () => {
      if (!selected) return;
      const r = await api.request<EvalRun>('POST', `/api/v1/prompts/${encodeURIComponent(selected)}/versions/${version}/evaluate`, {
        datasetVersion: Number(datasetVersion),
        taskClass,
      });
      setNotice(`Run ${r.runId.slice(0, 8)}: ${r.passed} passed, ${r.failed} failed, ${r.scorePct}% (threshold ${r.thresholdPct}%) — ${r.promotionAllowed ? 'promotable' : 'not promotable'}.`);
      await fetchPrompt(selected);
    });

  const promote = (v: VersionSummary, r: EvalRun | undefined) =>
    run(async () => {
      if (!selected) return;
      const active = prompts.find((p) => p.promptId === selected)?.activeVersion ?? null;
      const res = await api.request<Promotion>('POST', `/api/v1/prompts/${encodeURIComponent(selected)}/versions/${v.version}/promote`, {
        candidateChecksum: v.checksum,
        expectedActiveVersion: active,
        evalRunId: r?.runId ?? null,
      });
      setNotice(`${res.action}: v${res.activeVersion} is active${res.previousVersion ? ` (was v${res.previousVersion})` : ''}.`);
      await fetchList();
      await fetchPrompt(selected);
    });

  return (
    <section>
      <h2>Prompts</h2>
      <ErrorBox error={error} />
      {notice && <div className="ok" data-testid="prompt-notice">{notice}</div>}
      <div className="columns">
        <div>
          <h3>Registry</h3>
          <ul className="list">{prompts.map((p) => (
            <li key={p.promptId}><button className="link" onClick={() => void open(p.promptId)}>{p.promptId}</button>
              <span className="muted"> latest v{p.latestVersion}, active {p.activeVersion ? `v${p.activeVersion}` : 'none'}</span></li>
          ))}</ul>
          <h3>Register a version</h3>
          <div className="form">
            <label>Prompt id <input value={draft.promptId} onChange={(e) => setDraft({ ...draft, promptId: e.target.value })} data-testid="prompt-id" /></label>
            <label>System prompt <textarea rows={2} value={draft.systemPrompt} onChange={(e) => setDraft({ ...draft, systemPrompt: e.target.value })} /></label>
            <label>User template (variable: account) <textarea rows={3} value={draft.userTemplate} onChange={(e) => setDraft({ ...draft, userTemplate: e.target.value })} data-testid="prompt-template" /></label>
            <button disabled={busy || !draft.promptId} onClick={() => void register()} data-testid="prompt-register">Register</button>
          </div>
        </div>
        {selected && (
          <div>
            <h3>{selected}</h3>
            <table data-testid="prompt-versions">
              <thead><tr><th>v</th><th>Status</th><th>Checksum</th><th>By</th><th>Runs</th><th></th></tr></thead>
              <tbody>{versions.map((v) => {
                const latestRun = runs[v.version]?.[0];
                return (
                  <tr key={v.version}>
                    <td><button className="link" onClick={() => void run(async () => setDetail(await api.get(`/api/v1/prompts/${encodeURIComponent(selected)}/versions/${v.version}`)))}>v{v.version}</button></td>
                    <td><span className={`status p-${v.status}`}>{v.status}</span></td>
                    <td title={v.checksum}>{v.checksum.slice(0, 12)}</td><td>{v.createdBy}</td>
                    <td>{latestRun ? `${latestRun.scorePct}% ${latestRun.promotionAllowed ? '✓' : '✗'}` : '—'}</td>
                    <td>
                      <button disabled={busy} onClick={() => void evaluate(v.version)} data-testid={`evaluate-${v.version}`}>Evaluate</button>{' '}
                      <button disabled={busy || v.status === 'ACTIVE'} onClick={() => void promote(v, latestRun)} data-testid={`promote-${v.version}`}>Promote</button>
                    </td>
                  </tr>
                );
              })}</tbody>
            </table>
            <h3>Evaluation</h3>
            <div className="form">
              <label>Dataset version <input value={datasetVersion} onChange={(e) => setDatasetVersion(e.target.value)} data-testid="dataset-version" /></label>
              <label>Task class <select value={taskClass} onChange={(e) => setTaskClass(e.target.value)}>
                <option>SUMMARY</option><option>EXTRACTION</option><option>CLASSIFICATION</option><option>REASONING</option></select></label>
              <span className="muted">Registered datasets: {datasets.length ? datasets.map((d) => `v${d}`).join(', ') : 'none'}</span>
              <label>Cases (JSON; a published dataset version never changes) <textarea rows={6} value={datasetJson} onChange={(e) => setDatasetJson(e.target.value)} data-testid="dataset-json" /></label>
              <button disabled={busy} onClick={() => void putDataset()} data-testid="dataset-register">Register dataset</button>
            </div>
            {detail && <div className="panel"><button className="close" onClick={() => setDetail(null)}>×</button><pre>{JSON.stringify(detail, null, 2)}</pre></div>}
          </div>
        )}
      </div>
    </section>
  );
}
