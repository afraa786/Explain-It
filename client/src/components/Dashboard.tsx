import { useState } from 'react';
import '../styles/dashboard.css';

type Snapshot = {
  name: string; status: string; ecosystem: string; fileCount: number; symbolCount: number; relationshipCount: number;
  languages: string[]; files: { path: string; language: string; status: string }[];
  relationships: { source: string; target: string; type: string }[];
};
type SearchResult = { snippets: { path: string; startLine: number; endLine: number; content: string }[]; warnings: string[] };
type Answer = { status: string; text: string };

const dashboardApi = 'http://127.0.0.1:8080/api/dashboard';

export default function Dashboard() {
  const [token, setToken] = useState('');
  const [snapshot, setSnapshot] = useState<Snapshot | null>(null);
  const [search, setSearch] = useState('');
  const [results, setResults] = useState<SearchResult | null>(null);
  const [question, setQuestion] = useState('');
  const [answer, setAnswer] = useState<Answer | null>(null);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  async function call<T>(path: string, value?: string): Promise<T> {
    const response = await fetch(`${dashboardApi}/${path}`, {
      method: value === undefined ? 'GET' : 'POST',
      headers: { Authorization: `Bearer ${token}`, ...(value === undefined ? {} : { 'Content-Type': 'application/json' }) },
      ...(value === undefined ? {} : { body: JSON.stringify({ question: value }) }),
    });
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || `Request failed (${response.status})`);
    return data as T;
  }

  async function run(action: () => Promise<void>) {
    setBusy(true);
    setError('');
    try { await action(); } catch (err) { setError(err instanceof Error ? err.message : 'Request failed'); }
    finally { setBusy(false); }
  }

  return (
    <main className="wrap dash" id="main">
      <header className="dash-head">
        <h1>Local dashboard</h1>
        <p>Inspect a project&rsquo;s last complete CLI index. Everything here runs on your machine; open this page at localhost:5173 to connect.</p>
      </header>

      <section className="connect" aria-labelledby="connect-title">
        <div>
          <h2 id="connect-title">Connect to your project</h2>
          <p className="fine">
            Start the local Java server with a project path and an access token.{' '}
            <a href="https://github.com/afraa786/Explain-It#local-dashboard" target="_blank" rel="noreferrer">Read the setup steps<span className="sr-only"> (opens in a new tab)</span></a>.
          </p>
        </div>
        <form onSubmit={(e) => { e.preventDefault(); void run(async () => { setSnapshot(null); setResults(null); setAnswer(null); setSnapshot(await call<Snapshot>('snapshot')); }); }}>
          <label htmlFor="access">Access token</label>
          <div className="field-row">
            <input id="access" type="password" autoComplete="off" value={token} disabled={busy}
              onChange={(e) => { setToken(e.target.value); setSnapshot(null); setResults(null); setAnswer(null); setError(''); }}
              placeholder="Paste your local token" />
            <button className="btn btn-primary" disabled={busy || !token}>{busy ? 'Connecting' : 'Connect'}</button>
          </div>
        </form>
      </section>

      {error && <div className="notice" role="alert"><strong>Could not complete that.</strong> {error}</div>}

      {!snapshot ? (
        <section className="empty">
          <h2>No project connected yet.</h2>
          <p>Start the local server, paste its token above and choose Connect. Your project&rsquo;s files, symbols and relationships appear here.</p>
        </section>
      ) : (
        <>
          <section className="snapshot" aria-labelledby="project-title">
            <div>
              <h2 id="project-title">{snapshot.name}</h2>
              <p className="fine">{snapshot.ecosystem}. This is the last complete index, so files may have changed since.</p>
            </div>
            <p className="status">Index {snapshot.status.toLowerCase()}</p>
          </section>

          <dl className="figures">
            <div><dt>Indexed files</dt><dd>{snapshot.fileCount}</dd></div>
            <div><dt>Symbols</dt><dd>{snapshot.symbolCount}</dd></div>
            <div><dt>Relationships</dt><dd>{snapshot.relationshipCount}</dd></div>
            <div><dt>Languages</dt><dd className="figure-text">{snapshot.languages.join(', ') || 'None detected'}</dd></div>
          </dl>

          <div className="pair">
            <section aria-labelledby="files-title">
              <h2 id="files-title">Indexed files</h2>
              <p className="fine">Shows up to 500 files.</p>
              <div className="listing on-dark">
                {snapshot.files.length ? snapshot.files.map((file) => (
                  <div className="listing-row" key={file.path}><code>{file.path}</code><span>{file.language}</span></div>
                )) : <p className="listing-empty">No indexed files.</p>}
              </div>
            </section>
            <section aria-labelledby="edges-title">
              <h2 id="edges-title">Detected relationships</h2>
              <p className="fine">Shows up to 100. These come from parsing the index, so they are not a complete architecture diagram.</p>
              <div className="listing on-dark">
                {snapshot.relationships.length ? snapshot.relationships.map((edge, i) => (
                  <div className="listing-edge" key={`${edge.source}-${edge.target}-${i}`}>
                    <code>{edge.source}</code><span>{edge.type}</span><code>{edge.target}</code>
                  </div>
                )) : <p className="listing-empty">No relationships indexed.</p>}
              </div>
            </section>
          </div>

          <div className="pair">
            <section aria-labelledby="search-title">
              <h2 id="search-title">Search the code</h2>
              <p className="fine">Word search returns source snippets that were checked against the files by hash.</p>
              <form className="field-row" onSubmit={(e) => { e.preventDefault(); void run(async () => { setResults(null); setResults(await call<SearchResult>('search', search)); }); }}>
                <input aria-label="Search the code" value={search} onChange={(e) => setSearch(e.target.value)} placeholder="A symbol or a concept" maxLength={2000} />
                <button className="btn btn-quiet" disabled={busy || !search.trim()}>Search</button>
              </form>
              {results && (
                <div className="results">
                  {results.warnings.map((w) => <p className="fine" key={w}>{w}</p>)}
                  {results.snippets.length ? results.snippets.map((s) => (
                    <article className="snippet on-dark" key={`${s.path}:${s.startLine}`}>
                      <code className="snippet-path">{s.path}:{s.startLine}-{s.endLine}</code>
                      <pre>{s.content}</pre>
                    </article>
                  )) : <p>No verified matches found. Try a different word.</p>}
                </div>
              )}
            </section>
            <section aria-labelledby="ask-title">
              <h2 id="ask-title">Ask about the code</h2>
              <p className="fine">Uses local Ollama and checks every citation. Each question is answered on its own.</p>
              <form onSubmit={(e) => { e.preventDefault(); void run(async () => { setAnswer(null); setAnswer(await call<Answer>('ask', question)); }); }}>
                <label htmlFor="question" className="sr-only">Question</label>
                <textarea id="question" value={question} onChange={(e) => setQuestion(e.target.value)} placeholder="How does this project work?" maxLength={2000} />
                <button className="btn btn-primary" disabled={busy || !question.trim()}>Ask</button>
              </form>
              {answer && (
                <div className="answer-box">
                  <p className="fine">{answer.status}</p>
                  <pre>{answer.text}</pre>
                </div>
              )}
            </section>
          </div>
        </>
      )}
    </main>
  );
}
