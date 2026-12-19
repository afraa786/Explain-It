import { useState } from 'react';
import { Menu, X } from 'lucide-react';
import AnnotatedAnswer from './components/AnnotatedAnswer';
import Dashboard from './components/Dashboard';
import Install from './components/Install';
import { Features, HowItWorks, Privacy } from './components/LandingSections';
import logo from './assets/logo.png';

type Page = 'home' | 'dashboard';

const REPO = 'https://github.com/afraa786/Explain-It';

function Hero({ onDashboard }: { onDashboard: () => void }) {
  return (
    <section className="wrap hero" aria-labelledby="hero-title">
      <div className="hero-text">
        <h1 id="hero-title">Ask your codebase a question. Get the file and line back.</h1>
        <p className="lede">
          Explain-It scans a folder on your machine, works out what each project is built with, and answers
          questions about the code. Every answer points to the lines it came from.
        </p>
        <div className="actions">
          <a className="btn btn-primary" href="#install">Install the CLI</a>
          <button type="button" className="btn btn-quiet" onClick={onDashboard}>Open the dashboard</button>
        </div>
        <p className="fine">The dashboard runs on your machine with the CLI. This hosted page cannot see your projects.</p>
      </div>
      <AnnotatedAnswer />
    </section>
  );
}

export default function App() {
  const [page, setPage] = useState<Page>('home');
  const [menu, setMenu] = useState(false);

  function navigate(next: Page) {
    setPage(next);
    setMenu(false);
    window.scrollTo(0, 0);
  }

  return (
    <div className="explain">
      <a className="skip" href="#main">Skip to content</a>
      <header className="nav">
        <div className="wrap nav-inner">
          <button type="button" className="wordmark" onClick={() => navigate('home')} aria-label="Explain-it, back to the overview">
            <img className="logo logo-nav" src={logo} alt="Explain-it" width="640" height="236" />
          </button>
          <button
            type="button"
            className="menu-toggle"
            onClick={() => setMenu(!menu)}
            aria-label={menu ? 'Close navigation' : 'Open navigation'}
            aria-expanded={menu}
            aria-controls="site-nav"
          >
            {menu ? <X aria-hidden="true" /> : <Menu aria-hidden="true" />}
          </button>
          <nav id="site-nav" className={menu ? 'nav-links open' : 'nav-links'} aria-label="Main navigation">
            {page === 'home' ? (
              <>
                <a href="#install" onClick={() => setMenu(false)}>Install</a>
                <a href="#how" onClick={() => setMenu(false)}>How it works</a>
                <a href="#privacy" onClick={() => setMenu(false)}>Privacy</a>
              </>
            ) : (
              <button type="button" onClick={() => navigate('home')}>Back to overview</button>
            )}
            <a href={REPO} target="_blank" rel="noreferrer">GitHub<span className="sr-only"> (opens in a new tab)</span></a>
            {page === 'home' && <button type="button" className="btn btn-quiet" onClick={() => navigate('dashboard')}>Dashboard</button>}
          </nav>
        </div>
      </header>

      {page === 'home' ? (
        <main id="main">
          <Hero onDashboard={() => navigate('dashboard')} />
          <Install />
          <HowItWorks />
          <Features />
          <Privacy onDashboard={() => navigate('dashboard')} />
        </main>
      ) : (
        <Dashboard />
      )}

      <footer className="footer">
        <div className="wrap footer-inner">
          <img className="logo logo-footer" src={logo} alt="Explain-it" width="640" height="236" />
          <span>Understand what you build.</span>
          <div className="footer-links">
            <a href={REPO} target="_blank" rel="noreferrer">Source on GitHub<span className="sr-only"> (opens in a new tab)</span></a>
            <a href="https://www.npmjs.com/package/@appu_chippo/explainit" target="_blank" rel="noreferrer">npm package<span className="sr-only"> (opens in a new tab)</span></a>
          </div>
        </div>
      </footer>
    </div>
  );
}
