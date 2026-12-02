import { useEffect, useRef } from 'react';
import { Pause, Play, SkipBack, SkipForward } from 'lucide-react';
import type { Timeline, TimelineEvent } from './studioApi';
import { money, time } from './studioState';

const provenance = {
  LEDGER_OBSERVATION: 'Ledger observation',
  RECORDED_AUDIT: 'Recorded audit',
  DERIVED: 'Derived finding'
};

export default function TimeMachine({ timeline, active, evidenceId, playing, reduced, onSelect, onStep, onPlay }: {
  timeline: Timeline;
  active: TimelineEvent | undefined;
  evidenceId: string | null;
  playing: boolean;
  reduced: boolean;
  onSelect: (event: TimelineEvent) => void;
  onStep: (step: number) => void;
  onPlay: () => void;
}) {
  const timed = timeline.items.filter(event => event.timestamp !== null);
  const untimed = timeline.items.filter(event => event.timestamp === null);
  const index = timed.findIndex(event => event.id === active?.id);
  const totals = active?.stateAfter ?? [];
  const listRef = useRef<HTMLOListElement>(null);
  useEffect(() => {
    const list = listRef.current;
    const row = list?.children[index];
    if (!list || !row) return;
    const reveal = () => {
      const bounds = list.getBoundingClientRect();
      const record = row.getBoundingClientRect();
      if (record.top < bounds.top) list.scrollTop += record.top - bounds.top;
      else if (record.bottom > bounds.bottom) list.scrollTop += record.bottom - bounds.bottom;
    };
    reveal();
    const observer = new ResizeObserver(reveal);
    observer.observe(list);
    observer.observe(row);
    return () => observer.disconnect();
  }, [index]);
  function rows(events: TimelineEvent[]) {
    return events.map(event => (
      <li key={event.id}>
        <button type="button" className="lp-event" aria-pressed={event.id === active?.id}
          data-event-id={event.id} data-related={Boolean(evidenceId && event.evidenceIds.includes(evidenceId))}
          onClick={() => onSelect(event)}>
          <span className="lp-event-time">{time(event.timestamp)}</span>
          <span>{event.description}</span>
          <span className={'lp-provenance lp-' + event.provenance.toLowerCase()}>{provenance[event.provenance]}</span>
        </button>
      </li>
    ));
  }

  return (
    <section className="lp-replay" aria-labelledby="replay-title">
      <div className="lp-section-heading">
        <h2 id="replay-title">Financial Time Machine</h2>
        <div className="lp-replay-controls" aria-label="Replay controls">
          <button type="button" onClick={() => onStep(-1)} disabled={index <= 0} aria-label="Previous event">
            <SkipBack size={15} aria-hidden="true" />
          </button>
          {!reduced && <button type="button" onClick={onPlay} disabled={!timed.length} aria-label={playing ? 'Pause replay' : 'Play replay'}>
            {playing ? <Pause size={15} aria-hidden="true" /> : <Play size={15} aria-hidden="true" />}
          </button>}
          <button type="button" className="lp-primary" onClick={() => onStep(1)}
            disabled={index >= timed.length - 1}><SkipForward size={15} aria-hidden="true" /> Next event</button>
        </div>
      </div>
      {timed.length > 0 && <ol ref={listRef} className="lp-events" aria-label="Timed events">{rows(timed)}</ol>}
      {untimed.length > 0 && <details className="lp-untimed" open={active?.timestamp === null || undefined}>
        <summary>Unknown-time events ({untimed.length})</summary>
        <p>These records have no timestamp and stay outside timed replay.</p>
        <ol className="lp-events">{rows(untimed)}</ol>
      </details>}
      {!timeline.items.length && <p className="lp-muted">No replay events are available for this case.</p>}
      {active && <section className="lp-totals" aria-label="Historical replay totals">
        <h3>Observed totals at this event</h3>
        {totals.length > 0 ? totals.map(state => <dl key={state.currency}>
          {([['Ordered', state.ordered], ['Captured', state.paid], ['Refunded', state.refunded],
            ['Settled', state.settled], ['Net captured', state.netCaptured]] as const).map(([name, value]) =>
            <div key={name}><dt>{name}</dt><dd>{money(value, state.currency)}</dd></div>)}
        </dl>) : <p className="lp-muted">No financial totals are available for this event.</p>}
      </section>}
    </section>
  );
}
