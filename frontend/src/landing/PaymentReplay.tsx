import { useEffect, useState, useSyncExternalStore } from 'react';
import { Pause, Play, SkipBack, SkipForward } from 'lucide-react';
import { motion } from 'motion/react';
import { showcase, type ShowcaseScenario } from './showcaseScenarios';

const query = '(prefers-reduced-motion: reduce)';
function subscribe(callback: () => void) {
  const preference = window.matchMedia(query);
  preference.addEventListener('change', callback);
  return () => preference.removeEventListener('change', callback);
}
const reducedMotion = () => window.matchMedia(query).matches;

export default function PaymentReplay({ scenario, onScenario }: {
  scenario: ShowcaseScenario; onScenario: (scenario: ShowcaseScenario) => void;
}) {
  const { events: example, nodes, title, graph } = showcase[scenario];
  const [step, setStep] = useState(2);
  const [playing, setPlaying] = useState(false);
  const reduce = useSyncExternalStore(subscribe, reducedMotion);
  const current = example[step];
  const active = playing && !reduce && step < example.length - 1;

  useEffect(() => {
    if (!active) return;
    const timer = window.setTimeout(() => {
      setStep(step + 1);
      if (step + 1 === example.length - 1) setPlaying(false);
    }, 1450);
    return () => window.clearTimeout(timer);
  }, [active, step]);

  function select(index: number) {
    setPlaying(false);
    setStep(index);
  }

  function playFromStart() {
    if (reduce) {
      select(0);
      return;
    }
    setStep(0);
    setPlaying(true);
  }

  return <>
    <a className="lp-public-example-link" href="#payment-preview" onClick={playFromStart}>
      <Play size={16} aria-hidden="true" /> {reduce ? 'Explore example' : 'Play example'}
    </a>
    <section className="lp-preview" id="payment-preview" aria-labelledby="payment-preview-title">
      <header className="lp-preview-heading">
        <h2 id="payment-preview-title">Investigation replay</h2>
        <span>Synthetic illustration</span>
        <div className="lp-preview-scenarios" role="group" aria-label="Preview scenario">
          {(Object.keys(showcase) as ShowcaseScenario[]).map(id => <button key={id} type="button"
            aria-pressed={scenario === id} onClick={() => { onScenario(id); select(id === 'DUPLICATE_PAYMENT' ? 2 : 3); }}>
            {showcase[id].title}
          </button>)}
        </div>
      </header>
      <div className="lp-preview-body">
        <div className="lp-preview-graph" data-scenario={scenario} role="group" aria-label={graph}>
          <div aria-hidden="true" className="lp-preview-traces" data-step={step}>
            <i className="lp-trace-stem" /><i className="lp-trace-branch-one" /><i className="lp-trace-branch-two" />
            <i className="lp-trace-settlement-one" /><i className="lp-trace-settlement-two" />
          </div>
          {nodes.map(([name, placement, event, value, Icon]) => (
            <button className={'lp-preview-node lp-preview-' + placement} type="button" key={name}
              data-adjustment={step === 4 && scenario !== 'MISSING_SETTLEMENT' &&
                (placement === 'settlement-two' || placement === 'payment-two')}
              data-future={step < event} aria-pressed={step === event} onClick={() => select(event)}>
              <span><Icon size={15} aria-hidden="true" /> {name}</span>
              <span className="lp-preview-value">{value}</span>
            </button>
          ))}
        </div>
        <div className="lp-preview-inspector" aria-live="polite" aria-atomic="true">
          <p>{title}</p>
          <motion.div key={scenario + step} initial={reduce ? false : { opacity: .3, y: 4 }} animate={{ opacity: 1, y: 0 }}
            transition={{ duration: reduce ? 0 : .16 }}>
            <h3>{current.selected}</h3>
            <p>{current.detail}</p>
            <dl>
              {current.values.map(([name, value]) => <div key={name}><dt>{name}</dt><dd>{value}</dd></div>)}
            </dl>
          </motion.div>
        </div>
      </div>
      <div className="lp-preview-replay">
        <div className="lp-preview-controls" aria-label="Playback controls">
          <button type="button" aria-label="Previous preview event" disabled={!step} onClick={() => select(step - 1)}><SkipBack size={15} aria-hidden="true" /></button>
          {!reduce && <button type="button" aria-label={active ? 'Pause preview' : 'Play preview'}
            onClick={() => active ? setPlaying(false) : step === example.length - 1 ? playFromStart() : setPlaying(true)}>
            {active ? <Pause size={15} aria-hidden="true" /> : <Play size={15} aria-hidden="true" />}
          </button>}
          <button type="button" aria-label="Next preview event" disabled={step === example.length - 1} onClick={() => select(step + 1)}><SkipForward size={15} aria-hidden="true" /></button>
        </div>
        <ol className="lp-preview-events">
          {example.map(({ title, time }, index) => (
            <li key={title}>
              <button type="button" aria-pressed={step === index} onClick={() => select(index)}>
                <span>{title}</span><span className="lp-preview-value">{time}</span>
              </button>
            </li>
          ))}
        </ol>
      </div>
    </section>
  </>;
}
