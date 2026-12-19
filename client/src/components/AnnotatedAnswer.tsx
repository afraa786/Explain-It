import { useState } from 'react';
import '../styles/hero.css';

type Part = string | { k?: string; s?: string };
type Citation = { id: 1 | 2; from: number; to: number };

const FILE = 'src/services/bookService.js';

const CODE: Part[][] = [
  [{ k: 'const' }, ' books = ', { k: 'require' }, '(', { s: "'../data/books'" }, ');'],
  [],
  [{ k: 'function' }, ' findBook(id) {'],
  ['  ', { k: 'return' }, ' books.find((book) => book.id === id);'],
  ['}'],
  [],
  [{ k: 'function' }, ' addBook(title, author) {'],
  ['  ', { k: 'const' }, ' book = { id: books.length + 1, title, author };'],
  ['  books.push(book);'],
  ['  ', { k: 'return' }, ' book;'],
  ['}'],
  [],
  ['module.exports = { findBook, addBook };'],
];

const CITATIONS: Citation[] = [
  { id: 1, from: 3, to: 5 },
  { id: 2, from: 7, to: 11 },
];

function render(part: Part, i: number) {
  if (typeof part === 'string') return part;
  if (part.k) return <span key={i} className="tok-k">{part.k}</span>;
  return <span key={i} className="tok-s">{part.s}</span>;
}

/** An answer whose citations point at the exact lines it was built from. */
export default function AnnotatedAnswer() {
  const [active, setActive] = useState<1 | 2>(1);
  const current = CITATIONS.find((c) => c.id === active)!;

  function cite(id: 1 | 2) {
    return (
      <button
        key={id}
        type="button"
        className="cite"
        aria-pressed={active === id}
        aria-label={`Citation ${id}: ${FILE} lines ${CITATIONS[id - 1].from} to ${CITATIONS[id - 1].to}`}
        onClick={() => setActive(id)}
        onMouseEnter={() => setActive(id)}
        onFocus={() => setActive(id)}
      >
        {id}
      </button>
    );
  }

  return (
    <figure className="answer-card">
      <div className="answer-top">
        <p className="answer-ask"><code>$ explainit chat .</code></p>
        <p className="answer-question">What does bookService do?</p>
        <p className="answer-text">
          It exposes two functions. <code>findBook</code> looks a book up by its id <span className="nowrap">{cite(1)}.</span>{' '}
          <code>addBook</code> creates a book and adds it to the list <span className="nowrap">{cite(2)}.</span>
        </p>
      </div>
      <div className="source on-dark">
        <div className="source-head">
          <code>{FILE}</code>
          <code aria-live="polite">lines {current.from}–{current.to}</code>
        </div>
        <pre className="source-body" aria-label={`${FILE}, lines ${current.from} to ${current.to} highlighted`}>
          {CODE.map((line, i) => {
            const n = i + 1;
            const hit = n >= current.from && n <= current.to;
            return (
              <span key={n} className={hit ? 'ln hit' : 'ln'}>
                <span className="ln-no" aria-hidden="true">{n}</span>
                <span className="ln-text">{line.length ? line.map(render) : ' '}</span>
              </span>
            );
          })}
        </pre>
      </div>
      <figcaption className="answer-note">Sample output from a small Express project.</figcaption>
    </figure>
  );
}
