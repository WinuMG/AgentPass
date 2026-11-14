import { useCallback, useEffect, useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { getAccount, logout, type Account } from '../api/auth.ts'
import { ApiError, messageOf } from '../api/client.ts'
import { deletePasskey, listPasskeys, type PasskeyInfo } from '../api/passkeys.ts'
import { Alert } from '../components/Alert.tsx'
import { AuthLayout } from '../components/AuthLayout.tsx'
import { TextField } from '../components/TextField.tsx'
import { PasskeyError, createPasskey, isPasskeySupported } from '../lib/passkey.ts'
import { ROUTES } from '../routes.ts'

type State = { kind: 'loading' } | { kind: 'ready'; account: Account } | { kind: 'failed'; message: string }
type Notice = { tone: 'success' | 'error'; text: string; relogin?: boolean }

const dateTime = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' })

export default function AccountPage() {
  const navigate = useNavigate()
  const [state, setState] = useState<State>({ kind: 'loading' })
  const [loggingOut, setLoggingOut] = useState(false)
  const [passkeys, setPasskeys] = useState<PasskeyInfo[]>([])
  const [passkeyName, setPasskeyName] = useState('')
  const [adding, setAdding] = useState(false)
  const [notice, setNotice] = useState<Notice>()

  const loadPasskeys = useCallback(async () => {
    setPasskeys(await listPasskeys())
  }, [])

  useEffect(() => {
    let active = true
    getAccount()
      .then(async (account) => {
        if (!active) {
          return
        }
        setState({ kind: 'ready', account })
        try {
          const list = await listPasskeys()
          if (active) {
            setPasskeys(list)
          }
        } catch {
          // The list is a convenience; the page still works without it.
        }
      })
      .catch((err: unknown) => {
        if (!active) {
          return
        }
        if (err instanceof ApiError && err.status === 401) {
          navigate(ROUTES.login, { replace: true })
        } else {
          setState({ kind: 'failed', message: messageOf(err) })
        }
      })
    // React runs effects twice in development (StrictMode); ignore the answer of the first run.
    return () => {
      active = false
    }
  }, [navigate])

  async function handleLogout() {
    setLoggingOut(true)
    try {
      await logout()
      navigate(`${ROUTES.login}?logout`, { replace: true })
    } catch (err) {
      setState({ kind: 'failed', message: messageOf(err) })
      setLoggingOut(false)
    }
  }

  async function handleAddPasskey() {
    setNotice(undefined)
    setAdding(true)
    try {
      const added = await createPasskey(passkeyName)
      setPasskeyName('')
      setNotice({ tone: 'success', text: `Passkey "${added.name}" added` })
      await loadPasskeys()
    } catch (err) {
      if (err instanceof ApiError && err.code === 'reauth_required') {
        setNotice({ tone: 'error', text: 'For your security, please log in again to add a passkey.', relogin: true })
      } else if (!(err instanceof PasskeyError && err.cancelled)) {
        setNotice({ tone: 'error', text: err instanceof PasskeyError ? err.message : messageOf(err) })
      }
    } finally {
      setAdding(false)
    }
  }

  async function handleDelete(passkey: PasskeyInfo) {
    if (!window.confirm(`Remove the passkey "${passkey.name}"? You can no longer log in with it.`)) {
      return
    }
    setNotice(undefined)
    try {
      await deletePasskey(passkey.id)
      setNotice({ tone: 'success', text: `Passkey "${passkey.name}" removed` })
      await loadPasskeys()
    } catch (err) {
      setNotice({ tone: 'error', text: messageOf(err) })
    }
  }

  return (
    <AuthLayout title="Your account">
      {state.kind === 'loading' && (
        <p className="muted" aria-live="polite">
          Loading…
        </p>
      )}
      {state.kind === 'failed' && <Alert tone="error">{state.message}</Alert>}
      {state.kind === 'ready' && (
        <>
          <p>
            Logged in as <strong>{state.account.email}</strong>
          </p>
          <p className="muted">
            Since {dateTime.format(new Date(state.account.authTime))}
            {state.account.loginMethod === 'passkey' && ' with a passkey'}
          </p>

          <h2>Passkeys</h2>
          {notice !== undefined && (
            <Alert tone={notice.tone}>
              {notice.text}
              {notice.relogin && (
                <>
                  {' '}
                  <Link to={`${ROUTES.login}?reauth`}>Log in again</Link>
                </>
              )}
            </Alert>
          )}
          {passkeys.length === 0 ? (
            <p className="muted">No passkeys yet. A passkey lets you log in with your fingerprint, face or PIN.</p>
          ) : (
            <ul className="passkeys">
              {passkeys.map((passkey) => (
                <li key={passkey.id}>
                  <span>
                    <strong>{passkey.name}</strong>
                    {passkey.backedUp && <span className="muted"> · synced</span>}
                    <br />
                    <span className="muted">
                      Added {dateTime.format(new Date(passkey.createdAt))}
                      {passkey.lastUsedAt !== null &&
                        ` · last used ${dateTime.format(new Date(passkey.lastUsedAt))}`}
                    </span>
                  </span>
                  <button type="button" className="link" onClick={() => handleDelete(passkey)}>
                    Remove
                  </button>
                </li>
              ))}
            </ul>
          )}
          {isPasskeySupported() && (
            <>
              <TextField
                id="passkey-name"
                label="Name (optional)"
                hint="For example: Work laptop"
                maxLength={100}
                value={passkeyName}
                onChange={setPasskeyName}
              />
              <button type="button" onClick={handleAddPasskey} disabled={adding}>
                {adding ? 'Waiting for your device…' : 'Add a passkey'}
              </button>
            </>
          )}
        </>
      )}
      <button type="button" className="secondary" onClick={handleLogout} disabled={loggingOut}>
        {loggingOut ? 'Logging out…' : 'Log out'}
      </button>
    </AuthLayout>
  )
}
