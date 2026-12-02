import { Activity, ArrowRight } from 'lucide-react';
import { useState } from 'react';
import type { UserSession } from '../api';
import PaymentReplay from './PaymentReplay';
import { showcase, type ShowcaseScenario } from './showcaseScenarios';
import './landing.css';

const repository = 'https://github.com/moto23/LedgerPulse-Enterprise-Finance-Reconciliation-Observability-Platform';

export default function LandingPage({ session, busy, starting, error, onLaunch }: {
  session: UserSession | null;
  busy: boolean;
  starting: boolean;
  error: string;
  onLaunch: (scenario: ShowcaseScenario) => void;
}) {
  const [scenario, setScenario] = useState<ShowcaseScenario>('DUPLICATE_PAYMENT');
  const action = starting ? 'Starting demo backend…' : busy ? 'Opening workspace…'
    : session ? 'Resume workspace' : 'Launch interactive demo';
  const signIn = session ? '/studio/cases' : '/sign-in';
  const launch = (compact = false) => (
    <button type="button" className="lp-public-cta" onClick={() => onLaunch(scenario)} disabled={busy}>
      {compact && !busy && !session ? 'Launch demo' : action}<ArrowRight size={16} aria-hidden="true" />
    </button>
  );

  return <div className="lp-public">
    <a className="lp-public-skip" href="#main">Skip to content</a>
    <header className="lp-public-header lp-public-width">
      <a className="lp-public-brand" href="/" aria-label="LedgerPulse home"><Activity size={27} aria-hidden="true" /> LedgerPulse</a>
      <nav aria-label="Main navigation">
        <a className="lp-public-how" href="#workflow">How it works</a>
        <a href={repository}>GitHub</a>
        <a href={signIn}>{session ? 'Studio' : 'Sign in'}</a>
        {launch(true)}
      </nav>
    </header>
    <main className="lp-public-width" id="main">
      <section className="lp-public-hero" aria-labelledby="landing-title">
        <div className="lp-public-headline">
          <h1 id="landing-title">Trace what went wrong.</h1>
          <p>Reconcile ledgers, investigate payment, refund and settlement exceptions, and review synthetic corrections.</p>
        </div>
        <div className="lp-public-launch">{launch()}</div>
        <div className="lp-public-demo-status" role="status">
          {starting ? 'The demo is waking up. You can explore the scenarios while it starts.' : error}
        </div>
        <PaymentReplay scenario={scenario} onScenario={setScenario} />
        <div className="lp-preview-launch">
          <button type="button" className="lp-public-cta" disabled={busy} onClick={() => onLaunch(scenario)}>
            {busy ? action : 'Open scenario in studio'}<ArrowRight size={16} aria-hidden="true" />
          </button>
          <span>{showcase[scenario].title}</span>
        </div>
      </section>

      <section className="lp-public-section lp-public-editorial" id="workflow" aria-labelledby="workflow-title">
        <h2 id="workflow-title">Follow the evidence to a decision.</h2>
        <dl className="lp-public-capabilities">
          <div><dt>Evidence canvas</dt><dd>Follow the order to its captures and settlements. Select a record to inspect its links.</dd></div>
          <div><dt>Financial Time Machine</dt><dd>Step through events and see how captured and settled totals changed.</dd></div>
          <div><dt>AI investigation</dt><dd>Open an advisory case brief and inspect citations from case evidence and versioned policies when a provider is enabled.</dd></div>
          <div><dt>Resolution sandbox</dt><dd>Compare projected balances and submit a proposal. A separate manager account reviews it before an approved correction can be executed in private training.</dd></div>
        </dl>
      </section>

      <section className="lp-public-section lp-public-editorial" aria-labelledby="proof-title">
        <h2 id="proof-title">Built to withstand a replay.</h2>
        <div>
          <dl className="lp-public-proof">
            <div><dt>Kafka test deliveries</dt><dd>10,000</dd></div>
            <div><dt>Duplicates ignored</dt><dd>9,990</dd></div>
            <div><dt>Additional financial postings</dt><dd>0</dd></div>
          </dl>
          <p>Measured in the local Kafka replay benchmark.</p>
          <p>The authorization benchmark blocked 36 of 36 unauthorized attempts. PostgreSQL tests verified atomic ledger replacement and approved synthetic corrections.</p>
          <p className="lp-public-stack">React and React Flow for evidence. Spring Boot and PostgreSQL for cases and corrections. Kafka for replayable activity.</p>
        </div>
      </section>

      <section className="lp-public-section lp-public-editorial lp-public-close" aria-labelledby="demo-title">
        <h2 id="demo-title">Open your own case.</h2>
        <div>
          <p>Start an isolated analyst workspace. Choose a synthetic scenario and follow its evidence into the studio.</p>
          {launch()}
          {error && <p className="lp-public-demo-status">{error}</p>}
        </div>
      </section>
    </main>
    <footer className="lp-public-footer lp-public-width">
      <a className="lp-public-brand" href="/"><Activity size={24} aria-hidden="true" /> LedgerPulse</a>
      <nav aria-label="Footer navigation"><a href="#workflow">How it works</a><a href={repository}>GitHub</a>
        <a href={signIn}>{session ? 'Studio' : 'Sign in'}</a></nav>
    </footer>
  </div>;
}
