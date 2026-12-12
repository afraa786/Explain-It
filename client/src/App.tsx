import { useState } from 'react';
import { ArrowDownRight, ArrowRight, Check, ChevronRight, Copy, Github, Layers3, Menu, Search, Terminal, X } from 'lucide-react';
import Header from './components/Header';
import UploadCard from './components/UploadCard';
import ResultsDisplay from './components/ResultsDisplay';
import type { AnalysisResult } from './types/api';
import { analyzeProject } from './utils/api';

type Page = 'home' | 'dashboard' | 'zip';
type Snapshot = {
  name: string; status: string; ecosystem: string; fileCount: number; symbolCount: number; relationshipCount: number;
  languages: string[]; files: { path: string; language: string; status: string }[];
  relationships: { source: string; target: string; type: string }[];
};
type SearchResult = { snippets: { path: string; startLine: number; endLine: number; content: string }[]; warnings: string[] };
type Answer = { status: string; text: string };
const dashboardApi = 'http://127.0.0.1:8080/api/dashboard';

function CopyCommand({ command }: { command: string }) {
  const [state, setState] = useState<'idle' | 'copied' | 'failed'>('idle');
  async function copy() {
    try { await navigator.clipboard.writeText(command); setState('copied'); }
    catch { setState('failed'); }
  }
  return <div className="command"><span><i>$</i> {command}</span>
    <button onClick={copy} aria-label={`Copy ${command}`}>{state === 'copied' ? <Check size={16}/> : <Copy size={16}/>} {state === 'copied' ? 'Copied' : state === 'failed' ? 'Copy failed' : 'Copy'}</button>
  </div>;
}

function Landing({ navigate }: { navigate: (page: Page) => void }) {
  return <>
    <section className="hero wrap" id="overview">
      <div className="hero-copy"><div className="eyebrow"><span className="pulse"/> LOCAL-FIRST CODE INTELLIGENCE <span className="tag">OPEN SOURCE</span></div>
        <h1>Understand any codebase.<br/><em>Ask anything.</em></h1>
        <p>Your local-first AI codebase intelligence CLI. Explore architecture, trace dependencies, search semantically, and understand how your code works.</p>
        <div className="hero-actions"><button className="button primary" onClick={() => navigate('dashboard')}>Open dashboard <ArrowRight size={16}/></button><a className="button secondary" href="https://github.com/afraa786/Explain-It" target="_blank" rel="noreferrer"><Github size={16}/> View on GitHub</a></div>
        <p className="example-note">The dashboard runs locally with the CLI; this hosted page cannot access your projects.</p>
        <div className="hero-note"><span>01</span> YOUR CODE STAYS YOURS <span className="line"/> BUILT FOR DEVELOPERS</div>
      </div>
      <div className="terminal hero-terminal"><div className="terminal-bar"><div className="dots"><b/><b/><b/></div><span>GET STARTED / TERMINAL</span><Terminal size={14}/></div>
        <div className="terminal-body"><div className="small-label">INSTALL THE CLI <span className="tag">v0.1.2</span></div><CopyCommand command="npm install -g @appu_chippo/explainit"/>
          <div className="small-label space">GET STARTED</div><CopyCommand command="explainit --help"/><CopyCommand command="explainit doctor"/><div className="small-label space">SINGLE PROJECT</div><CopyCommand command="cd your-project"/><CopyCommand command="explainit"/><div className="small-label space">PROJECTS FOLDER</div><CopyCommand command="explainit scan <projects-folder>"/><CopyCommand command="explainit chat <projects-folder>"/>
          <div className="small-label space">OR RUN DIRECTLY</div><CopyCommand command="npx @appu_chippo/explainit"/>
          <p className="terminal-foot">Requires Node.js 18+ and Java 17+. Local inference also requires Ollama. Scan works without Ollama. <a className="tag" href="https://www.npmjs.com/package/@appu_chippo/explainit" target="_blank" rel="noreferrer">npm package ↗</a></p>
        </div></div>
    </section>
    <div className="ticker"><div className="wrap"><span>FROM QUESTIONS</span><span className="ticker-line"/><span>TO VERIFIED SOURCE</span><span className="ticker-line"/><span>WITHOUT LEAVING YOUR TERMINAL</span></div></div>
    <section className="section wrap" id="how"><div className="section-head"><div><div className="eyebrow">01 / THE WORKFLOW</div><h2>Get oriented, faster.</h2></div><p>Less time navigating unfamiliar files.<br/>More time understanding what matters.</p></div>
      <div className="steps">{[['01','Install Explain-It','Install the latest published CLI from npm or build it from source.'],['02','Open your project','Index a project locally, then launch the interactive assistant.'],['03','Ask better questions','Explore retrieved code and follow citations back to source.']].map(([n,title,body]) => <article key={n}><div className="step-number">{n} <ArrowDownRight size={18}/></div><h3>{title}</h3><p>{body}</p></article>)}</div>
    </section>
    <section className="section wrap capabilities" id="capabilities"><div className="section-head"><div><div className="eyebrow">02 / UNDER THE HOOD</div><h2>A clearer view of your code.</h2></div><p>Built around evidence, not guesses.</p></div>
      <div className="feature-grid">{[['Architecture & dependencies','Explore indexed symbols and their detected relationships.'],['Multi-language indexing','Index supported languages across your codebase.'],['Hybrid retrieval','Combine lexical and semantic retrieval when local embeddings are available.'],['Grounded answers','Get source references with file paths and line ranges.'],['Terminal assistant','Ask questions in an interactive, local-first workflow.'],['Your choice of inference','Use local Ollama, or explicitly approve a hosted request in the CLI.']].map(([title,body],i)=><article key={title}><span className="feature-index">0{i+1} / <Layers3 size={15}/></span><h3>{title}</h3><p>{body}</p></article>)}</div>
    </section>
    <section className="section wrap split" id="privacy"><div><div className="eyebrow">03 / BUILT ON TRUST</div><h2>Your code.<br/><em>Your context.</em></h2><p>Local mode keeps project analysis and inference on your machine. The CLI asks for explicit approval before sending retrieved evidence to a hosted provider.</p><button className="text-link" onClick={()=>navigate('dashboard')}>Explore the local dashboard <ArrowRight size={16}/></button></div>
      <div className="terminal example"><div className="terminal-bar"><div className="dots"><b/><b/><b/></div><span>ILLUSTRATIVE EXAMPLE</span><Terminal size={14}/></div><pre><span>$</span> explainit{'\n\n'}Welcome to Explain-It.{'\n\n'}<span>&gt;</span> How does authentication work?{'\n\n'}Authentication is handled through:{'\n'}- SecurityConfig.java{'\n'}- JwtAuthenticationFilter.java{'\n'}- AuthService.java{'\n\n'}<small>[Source references]</small></pre><div className="example-note">Illustration only. Not output from a real project.</div></div>
    </section>
    <section className="section wrap" id="repository"><div className="section-head"><div><div className="eyebrow">04 / PROJECT REPOSITORY</div><h2>Find Explain-It on GitHub.</h2><p>Explore the source code and documentation at afraa786/Explain-It.</p></div><a className="button secondary" href="https://github.com/afraa786/Explain-It" target="_blank" rel="noreferrer"><Github size={16}/> View repository <ArrowRight size={16}/></a></div></section>
  </>;
}

function ZipAnalyzer() {
  const [result, setResult] = useState<AnalysisResult | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  async function analyze(file: File) {
    setLoading(true); setError('');
    try { setResult(await analyzeProject(file)); }
    catch (err) { setError(err instanceof Error ? err.message : 'Analysis failed'); }
    finally { setLoading(false); }
  }
  return <div className="zip-page"><Header/><div className="wrap zip-intro"><div className="eyebrow">SEPARATE WORKFLOW</div><h2>ZIP project analysis</h2><p>Upload an archive to the configured analysis server. This is separate from the local CLI index and dashboard.</p></div>
    {result ? <ResultsDisplay result={result} onReset={() => setResult(null)}/> : <><UploadCard onAnalyze={analyze} isLoading={loading}/>{error && <p className="error wrap" role="alert">{error}</p>}</>}
  </div>;
}

function Dashboard() {
  const [token, setToken] = useState('');
  const [snapshot, setSnapshot] = useState<Snapshot | null>(null);
  const [search, setSearch] = useState('');
  const [results, setResults] = useState<SearchResult | null>(null);
  const [question, setQuestion] = useState('');
  const [answer, setAnswer] = useState<Answer | null>(null);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  async function call<T>(path: string, value?: string): Promise<T> {
    const response = await fetch(`${dashboardApi}/${path}`, { method: value === undefined ? 'GET' : 'POST',
      headers: { Authorization: `Bearer ${token}`, ...(value === undefined ? {} : { 'Content-Type': 'application/json' }) },
      ...(value === undefined ? {} : { body: JSON.stringify({ question: value }) }) });
    const data = await response.json();
    if (!response.ok) throw new Error(data.error || `Request failed (${response.status})`);
    return data as T;
  }
  async function run(action: () => Promise<void>) {
    setBusy(true); setError('');
    try { await action(); } catch (err) { setError(err instanceof Error ? err.message : 'Request failed'); }
    finally { setBusy(false); }
  }
  return <main className="wrap dashboard"><div className="dashboard-head"><div><div className="eyebrow">LOCAL WORKSPACE / DASHBOARD</div><h1>Codebase intelligence<span>.</span></h1><p>Inspect a configured project’s last complete CLI index. Run this frontend at localhost:5173 to connect.</p></div><span className="local-badge"><span/> LOCAL ONLY</span></div>
    <div className="connection panel"><div><h3>Connect to your project</h3><p>Start the local Java server with a configured project path and access token. <a href="https://github.com/afraa786/Explain-It#local-dashboard" target="_blank" rel="noreferrer">Setup instructions ↗</a></p></div>
      <form onSubmit={e=>{e.preventDefault(); void run(async()=>{ setSnapshot(null); setResults(null); setAnswer(null); setSnapshot(await call<Snapshot>('snapshot')); });}}><label htmlFor="access">Local access token</label><div className="input-row"><input id="access" type="password" autoComplete="off" value={token} disabled={busy} onChange={e=>{setToken(e.target.value); setSnapshot(null); setResults(null); setAnswer(null); setError('');}} placeholder="Enter your local token"/><button className="button primary" disabled={busy || !token}>Connect <ArrowRight size={15}/></button></div></form></div>
    {error && <div className="notice error" role="alert">{error}</div>}
    {!snapshot ? <div className="empty panel"><Terminal size={25}/><h3>Your project, once connected.</h3><p>No project data is loaded. Configure a local server and connect using your token.</p></div> : <>
      <div className="snapshot-bar"><div><div className="small-label">ACTIVE PROJECT</div><h2>{snapshot.name}</h2><p>{snapshot.ecosystem} · Last complete index; files may have changed since indexing.</p></div><span className="status">{snapshot.status}</span></div>
      <div className="stats"><article><span>INDEXED FILES</span><strong>{snapshot.fileCount}</strong></article><article><span>SYMBOLS</span><strong>{snapshot.symbolCount}</strong></article><article><span>RELATIONSHIPS</span><strong>{snapshot.relationshipCount}</strong></article><article><span>DETECTED LANGUAGES</span><strong className="languages">{snapshot.languages.join(', ') || 'None'}</strong></article></div>
      <div className="dashboard-grid"><section className="panel explorer"><div className="panel-heading"><div><div className="eyebrow">01 / PROJECT EXPLORER</div><h3>Indexed files</h3></div><span>UP TO 500</span></div><div className="file-list">{snapshot.files.length ? snapshot.files.map(file=><div key={file.path}><span className="file-icon">◇</span><code>{file.path}</code><small>{file.language}</small></div>) : <p>No indexed files.</p>}</div></section>
        <section className="panel graph"><div className="panel-heading"><div><div className="eyebrow">02 / ARCHITECTURE</div><h3>Detected relationships</h3></div><span>UP TO 100</span></div><p className="muted">Parsed relationships from the index, not a complete architecture diagram.</p><div className="edge-list">{snapshot.relationships.length ? snapshot.relationships.map((edge,i)=><div className="edge" key={`${edge.source}-${edge.target}-${i}`}><code>{edge.source}</code><span>{edge.type} →</span><code>{edge.target}</code></div>) : <p>No relationships indexed.</p>}</div></section></div>
      <div className="dashboard-grid"><section className="panel"><div className="eyebrow">03 / VERIFIED RETRIEVAL</div><h3>Search code</h3><p className="muted">Lexical search returns hash-verified source snippets.</p><form className="input-row" onSubmit={e=>{e.preventDefault(); void run(async()=>{setResults(null); setResults(await call<SearchResult>('search',search));});}}><input aria-label="Search code" value={search} onChange={e=>setSearch(e.target.value)} placeholder="Search symbols or concepts" maxLength={2000}/><button className="icon-button" disabled={busy || !search.trim()} aria-label="Search"><Search size={18}/></button></form>{results && <div className="search-results">{results.warnings.map(w=><p className="muted" key={w}>{w}</p>)}{results.snippets.length ? results.snippets.map(s=><article key={`${s.path}:${s.startLine}`}><strong>{s.path}:{s.startLine}-{s.endLine}</strong><pre>{s.content}</pre></article>) : <p>No verified matches found.</p>}</div>}</section>
        <section className="panel"><div className="eyebrow">04 / LOCAL ASSISTANT</div><h3>Ask your codebase</h3><p className="muted">Uses local Ollama and validated citations. Each question is independent.</p><form onSubmit={e=>{e.preventDefault(); void run(async()=>{setAnswer(null); setAnswer(await call<Answer>('ask',question));});}}><textarea aria-label="Question" value={question} onChange={e=>setQuestion(e.target.value)} placeholder="How does this project work?" maxLength={2000}/><button className="button primary" disabled={busy || !question.trim()}>Ask locally <ArrowRight size={15}/></button></form>{answer && <div className="answer"><span>{answer.status}</span><pre>{answer.text}</pre></div>}</section></div>
      <p className="supported">Parser support includes Java, JavaScript, TypeScript, Python, Go, Kotlin and C#. Detection is heuristic and varies by language.</p>
    </>}
  </main>;
}

export default function App() {
  const [page, setPage] = useState<Page>('home');
  const [menu, setMenu] = useState(false);
  function navigate(next: Page) { setPage(next); setMenu(false); window.scrollTo(0,0); }
  return <div className="site"><header className="nav"><div className="wrap nav-inner"><button className="brand" onClick={()=>navigate('home')}><span className="brand-mark">&gt;_</span> explain<span>-</span>it <small> / CODE INTELLIGENCE</small></button><button className="menu-toggle" onClick={()=>setMenu(!menu)} aria-label={menu ? 'Close navigation' : 'Open navigation'} aria-expanded={menu}>{menu ? <X/> : <Menu/>}</button><nav className={menu ? 'nav-links open' : 'nav-links'} aria-label="Main navigation"><button onClick={()=>navigate('home')}>Overview</button><button onClick={()=>navigate('zip')}>ZIP analysis</button><a href="https://github.com/afraa786/Explain-It" target="_blank" rel="noreferrer">GitHub ↗</a><button className="nav-cta" onClick={()=>navigate('dashboard')}>Dashboard <ChevronRight size={15}/></button></nav></div></header>
    {page === 'home' ? <main><Landing navigate={navigate}/></main> : page === 'zip' ? <main><ZipAnalyzer/></main> : <Dashboard/>}
    <footer><div className="wrap footer-inner"><span className="brand-mark">&gt;_</span><strong>explain-it</strong><span>UNDERSTAND WHAT YOU BUILD.</span><div><button onClick={()=>navigate('home')}>Overview</button><button onClick={()=>navigate('zip')}>ZIP analysis</button><a href="https://github.com/afraa786/Explain-It" target="_blank" rel="noreferrer">GitHub ↗</a></div></div></footer>
  </div>;
}
