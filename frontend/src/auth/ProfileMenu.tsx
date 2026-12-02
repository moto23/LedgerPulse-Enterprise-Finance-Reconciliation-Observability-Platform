import { useState } from 'react';
import type { FormEvent } from 'react';
import { changePassword, updateProfile, type UserSession } from '../api';
import { nameError, passwordError, PasswordField } from './AccountAccess';

export type ProfileActions = {
  onSignOut: () => void;
  onProfileUpdate: (user: UserSession) => void;
  onCredentialsChanged: () => void;
  sessionBusy: boolean;
};

export default function ProfileMenu({ user, onSignOut, onProfileUpdate, onCredentialsChanged, sessionBusy }:
    ProfileActions & { user: UserSession }) {
  const [section, setSection] = useState<'profile' | 'password' | null>(null);
  const [working, setWorking] = useState(false);
  const [notice, setNotice] = useState('');
  const name = user.displayName || (user.demo ? 'Guest analyst' : user.username);
  const initials = name.split(/\s+/).slice(0, 2).map(part => [...part][0]).join('').toUpperCase();
  const disabled = sessionBusy || working;

  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (disabled) return;
    const fields = new FormData(event.currentTarget);
    const value = (key: string) => String(fields.get(key) ?? '');
    const error = section === 'profile' ? nameError(value('fullName'))
      : passwordError(value('password'), value('confirmPassword'), user.email ?? '', name);
    if (error) { setNotice(error); return; }
    setWorking(true);
    setNotice('');
    try {
      if (section === 'profile') {
        onProfileUpdate(await updateProfile(value('fullName').trim()));
        setNotice('Profile updated.');
      } else {
        await changePassword({ currentPassword: value('currentPassword'),
          password: value('password'), confirmPassword: value('confirmPassword') });
        onCredentialsChanged();
      }
    } catch (error) {
      setNotice(error instanceof Error ? error.message : 'Account changes could not be saved.');
    } finally {
      setWorking(false);
    }
  }

  function open(next: 'profile' | 'password') {
    setNotice('');
    setSection(section === next ? null : next);
  }

  return <details className="lp-profile">
    <summary aria-label="Account profile">
      <span className="lp-profile-avatar" aria-hidden="true">{initials}</span>
      <span className="lp-profile-name">{name}</span>
    </summary>
    <section className="lp-profile-panel" aria-label="Account details">
      <dl>
        <div><dt>{user.demo ? 'Account' : user.email ? 'Email' : 'Username'}</dt>
          <dd>{user.demo ? 'Isolated guest demo' : user.email || user.username}</dd></div>
        {user.email && <div><dt>Email verification</dt><dd>{user.emailVerified ? 'Verified' : 'Unverified'}</dd></div>}
        <div><dt>Role</dt><dd>{user.role === 'MANAGER' ? 'Manager' : 'Analyst'}</dd></div>
        <div><dt>Workspace</dt><dd>{user.demo ? 'Isolated demo'
          : user.workspaceId === 'synthetic_training' ? 'Private training'
          : user.profileEditable ? 'Personal workspace' : user.workspaceId}</dd></div>
      </dl>
      {user.profileEditable ? <div className="lp-profile-actions">
        <button disabled={disabled} type="button" aria-expanded={section === 'profile'} onClick={() => open('profile')}>Profile settings</button>
        <button disabled={disabled} type="button" aria-expanded={section === 'password'} onClick={() => open('password')}>Change password</button>
      </div> : <p>{user.demo ? 'This guest workspace expires automatically.' : 'The deployment operator manages this account.'}</p>}
      {section && <form key={section} onSubmit={save}>
        {section === 'profile' ? <label>Full name<input name="fullName" autoComplete="name" defaultValue={name}
          required maxLength={200} /></label> : <>
          <PasswordField name="currentPassword" label="Current password" autocomplete="current-password" maxLength={512} />
          <PasswordField name="password" label="New password" autocomplete="new-password" />
          <PasswordField name="confirmPassword" label="Confirm password" autocomplete="new-password" />
          <p>Changing your password signs out every device.</p>
        </>}
        <button className="lp-profile-save" disabled={disabled}>{working ? 'Saving…' : 'Save changes'}</button>
      </form>}
      {notice && <p role="status">{notice}</p>}
      <button disabled={disabled} type="button" onClick={onSignOut}>Sign out</button>
    </section>
  </details>;
}
