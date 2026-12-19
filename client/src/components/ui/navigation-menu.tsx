import * as React from 'react';
import { motion, useMotionValueEvent, useReducedMotion, useScroll, type Variants } from 'framer-motion';
import { Menu, X } from 'lucide-react';
import { cn } from '@/lib/utils';
import '@/styles/nav.css';

export type NavItem =
  | { kind: 'link'; label: string; href: string; external?: boolean }
  | { kind: 'action'; label: string; onSelect: () => void; emphasis?: boolean };

type Props = {
  logo: string;
  logoAlt: string;
  items: NavItem[];
  onLogo: () => void;
};

const COLLAPSE_AFTER = 150; // px scrolled before the bar shrinks
const EXPAND_AFTER_UP = 80; // px scrolled back up before it opens again
const MOBILE = '(max-width: 40rem)';

const linksVariants: Variants = {
  expanded: {
    width: 'auto',
    opacity: 1,
    transition: { type: 'spring', damping: 22, stiffness: 260, staggerChildren: 0.05, delayChildren: 0.05 },
  },
  collapsed: {
    width: 0,
    opacity: 0,
    transition: { type: 'spring', damping: 24, stiffness: 300, when: 'afterChildren', staggerChildren: 0.03, staggerDirection: -1 },
  },
};

const itemVariants: Variants = {
  expanded: { opacity: 1, x: 0, transition: { type: 'spring', damping: 18 } },
  collapsed: { opacity: 0, x: -14, transition: { duration: 0.15 } },
};

function useMediaQuery(query: string) {
  const [matches, setMatches] = React.useState(() => window.matchMedia(query).matches);
  React.useEffect(() => {
    const media = window.matchMedia(query);
    const update = () => setMatches(media.matches);
    update();
    media.addEventListener('change', update);
    return () => media.removeEventListener('change', update);
  }, [query]);
  return matches;
}

/**
 * A sticky pill navigation. The logo stays visible at every scroll position;
 * the links fold away when scrolling down and return when scrolling up or
 * when the menu button is used.
 */
export function AnimatedNav({ logo, logoAlt, items, onLogo }: Props) {
  const reduce = useReducedMotion();
  const mobile = useMediaQuery(MOBILE);
  const [expanded, setExpanded] = React.useState(true);
  const [open, setOpen] = React.useState(false);
  const { scrollY } = useScroll();
  const last = React.useRef(0);
  const collapsedAt = React.useRef(0); // furthest scroll position reached while collapsed

  useMotionValueEvent(scrollY, 'change', (latest) => {
    const previous = last.current;
    if (expanded && latest > previous && latest > COLLAPSE_AFTER) {
      setExpanded(false);
      collapsedAt.current = latest;
    } else if (!expanded) {
      // Measure the climb from the furthest point reached while collapsed.
      if (latest > previous) collapsedAt.current = Math.max(collapsedAt.current, latest);
      else if (collapsedAt.current - latest > EXPAND_AFTER_UP) setExpanded(true);
    }
    last.current = latest;
  });

  const showLinks = mobile ? open : expanded;

  function toggle() {
    if (mobile) setOpen(!open);
    else setExpanded(!expanded);
  }

  function choose(action?: () => void) {
    setOpen(false);
    action?.();
  }

  const renderItem = (item: NavItem) => {
    const hidden = !showLinks;
    if (item.kind === 'action') {
      return (
        <motion.button
          key={item.label}
          type="button"
          variants={itemVariants}
          tabIndex={hidden ? -1 : 0}
          className={cn('pill-link', item.emphasis && 'pill-cta')}
          onClick={() => choose(item.onSelect)}
        >
          {item.label}
        </motion.button>
      );
    }
    return (
      <motion.a
        key={item.label}
        variants={itemVariants}
        tabIndex={hidden ? -1 : 0}
        className="pill-link"
        href={item.href}
        {...(item.external ? { target: '_blank', rel: 'noreferrer' } : {})}
        onClick={() => choose()}
      >
        {item.label}
        {item.external && <span className="sr-only"> (opens in a new tab)</span>}
      </motion.a>
    );
  };

  return (
    <div className="nav-fixed">
      <motion.nav
        className={cn('pill', mobile && 'pill-mobile')}
        aria-label="Main navigation"
        initial={reduce ? false : { y: -70, opacity: 0 }}
        animate={{ y: 0, opacity: 1 }}
        transition={reduce ? { duration: 0 } : { type: 'spring', damping: 20, stiffness: 240 }}
      >
        <button type="button" className="pill-logo" onClick={() => choose(onLogo)} aria-label={`${logoAlt}, back to the overview`}>
          <img src={logo} alt={logoAlt} width="640" height="236" />
        </button>

        {!mobile && (
          <motion.div
            className="pill-links"
            variants={linksVariants}
            initial={false}
            animate={reduce ? undefined : expanded ? 'expanded' : 'collapsed'}
            style={reduce ? { width: expanded ? 'auto' : 0, opacity: expanded ? 1 : 0 } : undefined}
            aria-hidden={!expanded}
            id="site-nav-links"
          >
            {items.map(renderItem)}
          </motion.div>
        )}

        <button
          type="button"
          className={cn('pill-toggle', !mobile && expanded && 'pill-toggle-quiet')}
          onClick={toggle}
          aria-label={showLinks ? 'Close navigation' : 'Open navigation'}
          aria-expanded={showLinks}
          aria-controls={mobile ? 'site-nav-sheet' : 'site-nav-links'}
        >
          {showLinks ? <X aria-hidden="true" size={20} /> : <Menu aria-hidden="true" size={20} />}
        </button>

        {mobile && open && (
          <div className="pill-sheet" id="site-nav-sheet">
            {items.map(renderItem)}
          </div>
        )}
      </motion.nav>
    </div>
  );
}

export default AnimatedNav;
