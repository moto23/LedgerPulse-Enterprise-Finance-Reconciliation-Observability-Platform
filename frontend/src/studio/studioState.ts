import { useCallback, useEffect, useState, useSyncExternalStore } from 'react';
import { request } from '../api';

const navigation = 'ledgerpulse-studio-navigation';
const locationSnapshot = () => window.location.pathname + window.location.search;
function subscribe(callback: () => void) {
  window.addEventListener('popstate', callback);
  window.addEventListener(navigation, callback);
  return () => {
    window.removeEventListener('popstate', callback);
    window.removeEventListener(navigation, callback);
  };
}
export function useStudioLocation() {
  return useSyncExternalStore(subscribe, locationSnapshot);
}
export function navigateStudio(path: string, replace = false) {
  if (path === locationSnapshot()) return;
  if (replace) window.history.replaceState(null, '', path);
  else window.history.pushState(null, '', path);
  window.dispatchEvent(new Event(navigation));
}

type Load<T> = (path: string, signal: AbortSignal) => Promise<T>;
type Result<T> = { path: string; data: T | null; error: Error | null };
const read = <T>(path: string, signal: AbortSignal) => request<T>(path, { signal });

export function useResource<T>(path: string | null, load: Load<T> = read<T>) {
  const [result, setResult] = useState<Result<T> | null>(null);
  const [revision, setRevision] = useState(0);
  const refresh = useCallback(() => setRevision(value => value + 1), []);
  const retry = useCallback(() => {
    setResult(null);
    setRevision(value => value + 1);
  }, []);
  useEffect(() => {
    if (!path) return;
    const controller = new AbortController();
    load(path, controller.signal).then(
      data => { if (!controller.signal.aborted) setResult({ path, data, error: null }); },
      error => { if (!controller.signal.aborted) setResult({ path, data: null, error }); }
    );
    return () => controller.abort();
  }, [path, load, revision]);
  const current = result?.path === path ? result : null;
  return { data: current?.data ?? null, error: current?.error ?? null, loading: Boolean(path && !current), retry, refresh };
}

export function label(raw: string | null | undefined) {
  if (!raw) return 'Unknown';
  const plain = raw.replaceAll('_', ' ').toLowerCase();
  return plain.charAt(0).toUpperCase() + plain.slice(1);
}

const dateFormatter = new Intl.DateTimeFormat('en-GB', {
  day: '2-digit', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit', second: '2-digit',
  timeZone: 'UTC', timeZoneName: 'short'
});
export function time(value: string | null) {
  return value ? dateFormatter.format(new Date(value)) : 'Unknown time';
}
export function money(value: string | null, currency: string | null) {
  if (value === null || !currency) return 'Amount unavailable';
  const [whole, decimal] = value.split('.');
  return currency + ' ' + whole.replace(/\B(?=(\d{3})+(?!\d))/g, ',') + (decimal === undefined ? '' : '.' + decimal);
}
