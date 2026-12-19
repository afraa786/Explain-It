import '../styles/sections.css';

const STEPS: [string, string][] = [
  ['Install Explain-It', 'Install the latest published CLI from npm, or build it from source.'],
  ['Point it at a folder', 'Scan or chat with a projects folder. Chat needs no index.'],
  ['Follow the citations', 'Each answer lists the file and line it came from, so you can check it yourself.'],
];

const FEATURES: [string, string][] = [
  ['See how it fits together', 'Explore indexed symbols and the relationships detected between them.'],
  ['Works across languages', 'Parser support includes Java, JavaScript, TypeScript, Python, Go, Kotlin and C#. Detection is heuristic and varies by language.'],
  ['Search by word and by meaning', 'Combines lexical and semantic retrieval when local embeddings are available.'],
  ['Answers with sources', 'Get source references with file paths and line ranges.'],
  ['Chat in your terminal', 'Ask questions in an interactive, local-first workflow.'],
  ['You choose where answers run', 'Use local Ollama, or explicitly approve a hosted request in the CLI.'],
];

export function HowItWorks() {
  return (
    <section className="section" id="how" aria-labelledby="how-title">
      <div className="wrap section-grid">
        <h2 id="how-title">Three steps from folder to answer.</h2>
        <ol className="steps">
          {STEPS.map(([title, text]) => (
            <li key={title}>
              <h3>{title}</h3>
              <p>{text}</p>
            </li>
          ))}
        </ol>
      </div>
    </section>
  );
}

export function Features() {
  return (
    <section className="section" id="features" aria-labelledby="features-title">
      <div className="wrap section-grid">
        <div className="section-intro">
          <h2 id="features-title">Built around evidence, not guesses.</h2>
        </div>
        <dl className="features">
          {FEATURES.map(([title, text]) => (
            <div key={title}>
              <dt>{title}</dt>
              <dd>{text}</dd>
            </div>
          ))}
        </dl>
      </div>
    </section>
  );
}

export function Privacy({ onDashboard }: { onDashboard: () => void }) {
  return (
    <section className="section" id="privacy" aria-labelledby="privacy-title">
      <div className="wrap section-grid">
        <h2 id="privacy-title">Your code stays on your machine.</h2>
        <div className="privacy-body">
          <p>
            Local mode keeps project analysis and model answers on your machine. Before the CLI sends any retrieved
            code to a hosted provider, it asks for your approval.
          </p>
          <p>
            Chat answers come from the code&rsquo;s structure and cite the file and line. Text written by a model is
            optional, and it is labelled as unverified.
          </p>
          <div>
            <button type="button" className="btn btn-quiet" onClick={onDashboard}>Open the local dashboard</button>
          </div>
        </div>
      </div>
    </section>
  );
}
