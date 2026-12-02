import { useEffect, useState } from 'react';
import type { FormEvent } from 'react';
import { authOptions, type AuthOptions } from '../api';
import './auth.css';

const common = new Set(['password', 'passwordpassword', 'qwerty', 'qwertyuiop', 'letmein', 'letmeinletmein',
  'welcome', 'admin', 'administrator', 'passwordispassword', 'correcthorsebatterystaple', 'iloveyou',
  'iloveyouiloveyou', 'thisisapassword', 'ledgerpulse']);

export function passwordError(password: string, confirmation: string, email = '', name = '') {
  if ([...password].length < 15 || [...password].length > 128) return 'Use a password of 15 to 128 characters.';
  if (password !== confirmation) return 'Passwords must match.';
  const lower = password.toLowerCase().trim();
  if (common.has(lower.replace(/[^a-z]/g, '')) || lower === email.toLowerCase().trim()
      || lower === name.toLowerCase().trim() || /^(\d{1,4}|[a-z])\1{4,}$/.test(lower.replace(/[^a-z0-9]/g, ''))) {
    return 'Choose a less common password or passphrase.';
  }
  return '';
}

export function nameError(name: string) {
  return !name.trim() || [...name.trim()].length > 100 || /[\u0000-\u001f\u007f-\u009f]/.test(name)
    ? 'Enter a full name of up to 100 characters.' : '';
}

export type Registration = { fullName: string; email: string; password: string; confirmPassword: string; invite: string };

export function PasswordField({ name, label, autocomplete, describedBy, maxLength = 256 }: {
  name: string; label: string; autocomplete: 'new-password' | 'current-password'; describedBy?: string; maxLength?: number;
}) {
  const [show, setShow] = useState(false);
  return <div className="lp-password-field">
    <label>{label}<input name={name} type={show ? 'text' : 'password'} autoComplete={autocomplete}
      required maxLength={maxLength} aria-describedby={describedBy} /></label>
    <button type="button" aria-label={(show ? 'Hide ' : 'Show ') + label.toLowerCase()}
      aria-pressed={show} onClick={() => setShow(!show)}>{show ? 'Hide' : 'Show'}</button>
  </div>;
}

export default function AccountAccess({ loading, busy, starting, message, onSignIn, onRegister, onDemo }: {
  loading: boolean; busy: boolean; starting: boolean; message: string;
  onSignIn: (identifier: string, password: string, remember: boolean) => void;
  onRegister: (details: Registration) => Promise<boolean>;
  onDemo: () => void;
}) {
  const [mode, setMode] = useState<'login' | 'register'>('login');
  const [options, setOptions] = useState<AuthOptions | null>(null);
  const [validation, setValidation] = useState('');
  const [registered, setRegistered] = useState(false);
  const hosted = import.meta.env.VITE_DEPLOYMENT_SPLIT === 'true';
  useEffect(() => {
    if (loading) return;
    const controller = new AbortController();
    authOptions(controller.signal).then(setOptions).catch(() => {});
    return () => controller.abort();
  }, [loading]);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = new FormData(event.currentTarget);
    const value = (key: string) => String(form.get(key) ?? '');
    setValidation('');
    if (mode === 'login') {
      if (!value('username').trim()) { setValidation('Enter your email or username.'); return; }
      onSignIn(value('username').trim(), value('password'), form.has('remember'));
      return;
    }
    const details = { fullName: value('fullName').trim(), email: value('email').trim(),
      password: value('password'), confirmPassword: value('confirmPassword'), invite: value('invite').trim() };
    const email = details.email.toLowerCase();
    const at = email.indexOf('@');
    const validEmail = at > 0 && at <= 64 && email.length <= 254 && !email.includes('..') && !email.startsWith('.')
      && email[at - 1] !== '.' && /^[a-z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)+$/.test(email);
    const error = nameError(details.fullName) || (!validEmail ? 'Enter a valid email address of up to 254 characters.' : '')
      || passwordError(details.password, details.confirmPassword, email, details.fullName)
      || (!/^[A-Za-z0-9_-]{43}$/.test(details.invite) ? 'Enter the invitation code provided by the operator.' : '');
    if (error) { setValidation(error); return; }
    if (await onRegister(details)) {
      setRegistered(true);
      setMode('login');
    }
  }

  function switchMode() {
    setValidation('');
    setRegistered(false);
    setMode(mode === 'login' ? 'register' : 'login');
  }

  return <main className="lp-studio lp-signin lp-account-access">
    <div className="lp-signin-form">
      <a href="/">Back to LedgerPulse</a>
      <h1>{mode === 'login' ? 'Sign in to LedgerPulse' : 'Create an analyst account'}</h1>
      {loading ? <p role="status">Checking session…</p> : <>
        {mode === 'register' && <p>Use an operator-issued invitation to open an isolated analyst workspace. Email recovery is unavailable.</p>}
        {registered && <p role="status">Account created. Sign in with your email and password.</p>}
        {starting && <p role="status">The backend is starting. This can take a few minutes.</p>}
        {!starting && busy && <p role="status">{mode === 'register' ? 'Creating account…' : 'Connecting…'}</p>}
        <form key={mode} onSubmit={submit}>
          {mode === 'register' ? <>
            <label>Full name<input name="fullName" autoComplete="name" required maxLength={200} /></label>
            <label>Email<input name="email" type="email" autoComplete="email" required maxLength={254} /></label>
            <label>Invitation code<input name="invite" autoComplete="off" spellCheck={false} required maxLength={43} /></label>
            <small id="lp-password-rules">Use 15–128 characters. Spaces, symbols and pasted passphrases are supported.</small>
          </> : <label>Email or username<input name="username" autoComplete="username" required maxLength={254} /></label>}
          <PasswordField name="password" label="Password" autocomplete={mode === 'register' ? 'new-password' : 'current-password'}
            describedBy={mode === 'register' ? 'lp-password-rules' : undefined} maxLength={mode === 'login' ? 512 : 256} />
          {mode === 'register' ? <PasswordField name="confirmPassword" label="Confirm password" autocomplete="new-password" />
            : (options?.rememberDevice ?? hosted) && <label className="lp-remember-device"><input type="checkbox" name="remember" />
              Remember this device for up to 30 days</label>}
          {(validation || message) && <p className="lp-auth-error" role="alert">{validation || message}</p>}
          <button className="lp-primary" disabled={busy}>{mode === 'login' ? 'Sign in' : 'Create account'}</button>
        </form>
        <div className="lp-auth-alternatives">
          {((options?.inviteRegistration ?? hosted) || mode === 'register') && <button type="button" disabled={busy} onClick={switchMode}>
            {mode === 'login' ? 'Create account with an invitation' : 'Return to sign in'}</button>}
          <button type="button" onClick={onDemo} disabled={busy}>
            {starting ? 'Starting demo backend…' : 'Start isolated demo'}</button>
        </div>
      </>}
    </div>
  </main>;
}
