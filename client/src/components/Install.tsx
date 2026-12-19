import CopyButton from './CopyButton';
import '../styles/install.css';

const COMMANDS: [string, string][] = [
  ['explainit', 'Open the menu: scan, index, chat and doctor.'],
  ['explainit doctor', 'Check Java, Ollama and your models.'],
  ['explainit scan <projects-folder>', 'List the technologies, languages and frameworks across all your projects.'],
  ['explainit index <projects-folder>', 'Build the search index. Optional.'],
  ['explainit chat <projects-folder>', 'Ask questions. Answers cite the file and line.'],
  ['explainit --help', 'List every command.'],
  ['npx @appu_chippo/explainit', 'Run it once without installing.'],
];

export default function Install() {
  return (
    <section className="section" id="install" aria-labelledby="install-title">
      <div className="wrap section-grid">
        <div className="section-intro">
          <h2 id="install-title">Install it in one command.</h2>
          <p className="fine">
            Needs Node.js 18+ and Java 17+. Scanning and chat work without Ollama, which only adds model-written
            wording.
          </p>
        </div>
        <div className="install-body">
          <div className="install-main on-dark">
            <code><span className="prompt" aria-hidden="true">$ </span>npm install -g @appu_chippo/explainit</code>
            <CopyButton command="npm install -g @appu_chippo/explainit" />
          </div>
          <h3 className="commands-title">Then run</h3>
          <dl className="commands">
            {COMMANDS.map(([command, text]) => (
              <div className="command-row" key={command}>
                <dt><code>{command}</code></dt>
                <dd>{text}</dd>
                <CopyButton command={command} />
              </div>
            ))}
          </dl>
          <p className="fine">
            Also on <a href="https://www.npmjs.com/package/@appu_chippo/explainit" target="_blank" rel="noreferrer">npm<span className="sr-only"> (opens in a new tab)</span></a>.
          </p>
        </div>
      </div>
    </section>
  );
}
