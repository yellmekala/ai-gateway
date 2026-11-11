import { ApiError } from './api';

/** One way to show a failure: the gateway's code and message, the advice, and the correlation id to quote. */
export function ErrorBox({ error }: { error: unknown }) {
  if (!error) return null;
  if (error instanceof ApiError) {
    return (
      <div className="error" role="alert" data-testid="error">
        <strong>{error.status} {error.code}</strong> — {error.message}
        {error.advice && <div>{error.advice}</div>}
        {error.correlationId && <div className="muted">correlation id {error.correlationId}</div>}
      </div>
    );
  }
  const message = error instanceof Error ? error.message : String(error);
  const network = error instanceof TypeError;
  return (
    <div className="error" role="alert" data-testid="error">
      {network ? 'The gateway could not be reached (network error or a CORS refusal).' : message}
    </div>
  );
}
