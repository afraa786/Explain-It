import { useState } from 'react';
import { AnimatedNav, type NavItem } from '@/components/ui/navigation-menu';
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

  function navigate(next: Page) {
    setPage(next);
    window.scrollTo(0, 0);
  }

  const items: NavItem[] =
    page === 'home'
      ? [
          { kind: 'link', label: 'Install', href: '#install' },
          { kind: 'link', label: 'How it works', href: '#how' },
          { kind: 'link', label: 'Privacy', href: '#privacy' },
          { kind: 'link', label: 'GitHub', href: REPO, external: true },
          { kind: 'action', label: 'Dashboard', onSelect: () => navigate('dashboard'), emphasis: true },
        ]
      : [
          { kind: 'action', label: 'Back to overview', onSelect: () => navigate('home') },
          { kind: 'link', label: 'GitHub', href: REPO, external: true },
        ];

  return (
    <div className="explain">
      <a className="skip" href="#main">Skip to content</a>
      <AnimatedNav logo={logo} logoAlt="Explain-it" items={items} onLogo={() => navigate('home')} />
      <div className="nav-spacer" aria-hidden="true" />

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
