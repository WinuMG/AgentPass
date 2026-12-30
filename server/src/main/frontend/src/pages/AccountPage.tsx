import { useCallback, useEffect, useState, type FormEvent } from 'react'
import { Link, useNavigate, useSearchParams } from 'react-router'
import { getAccount, logout, type Account } from '../api/auth.ts'
import { ApiError, messageOf } from '../api/client.ts'
import { deletePasskey, listPasskeys, type PasskeyInfo } from '../api/passkeys.ts'
import { CODE_MISSING, disableTotp, readCode } from '../api/totp.ts'
import { Alert } from '../components/Alert.tsx'
import { AuthLayout } from '../components/AuthLayout.tsx'
import { CodeField } from '../components/CodeField.tsx'
import { TextField } from '../components/TextField.tsx'
import { useConfirm } from '../lib/useConfirm.tsx'
import { PasskeyError, createPasskey, isPasskeySupported } from '../lib/passkey.ts'
import { ROUTES } from '../routes.ts'

type State = { kind: 'loading' } | { kind: 'ready'; account: Account } | { kind: 'failed'; message: string }
type Notice = { tone: 'success' | 'error'; text: string; relogin?: boolean }

const dateTime = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' })

export default function AccountPage() {
  const navigate = useNavigate()
  const [params] = useSearchParams()
  const [state, setState] = useState<State>({ kind: 'loading' })
  const [loggingOut, setLoggingOut] = useState(false)
  const [passkeys, setPasskeys] = useState<PasskeyInfo[]>([])
  const [passkeyName, setPasskeyName] = useState('')
  const [adding, setAdding] = useState(false)
  const [notice, setNotice] = useState<Notice>()
  const { ask, dialog } = useConfirm()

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
    const sure = await ask({
      title: `Remove the passkey "${passkey.name}"?`,
      text: 'You can no longer log in or approve with it.',
      yes: 'Remove',
      no: 'Keep it',
      danger: true,
    })
    if (!sure) {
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
      {dialog}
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

          <Overview account={state.account} passkeys={passkeys.length} />

          <TwoStepSection
            enabled={state.account.totpEnabled}
            justTurnedOn={params.get('totp') === 'on'}
            onChange={(totpEnabled) => setState({ kind: 'ready', account: { ...state.account, totpEnabled } })}
          />

          <section aria-labelledby="agents-heading">
            <h2 id="agents-heading">Connected agents</h2>
            <p>
              AI agents you allowed to act for you, and for how long.{' '}
              <Link to={ROUTES.connectedAgents}>See and revoke them</Link>
            </p>
          </section>

          <section aria-labelledby="approvals-heading">
            <h2 id="approvals-heading">Approvals</h2>
            <p>
              When an agent needs your OK for something risky, such as a payment, it waits here.{' '}
              <Link to={ROUTES.approve}>Open approvals</Link>
            </p>
          </section>

          <h2 id="passkeys">Passkeys</h2>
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
                  <button type="button" className="link" aria-label={`Remove ${passkey.name}`}
                    onClick={() => handleDelete(passkey)}>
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

/** The page's home view: the user's agents, what waits for them, and how safe their sign-in is, one click away. */
function Overview({ account, passkeys }: { account: Account; passkeys: number }) {
  const agents = account.connectedAgents ?? 0
  const waiting = account.approvalsWaiting ?? 0
  return (
    <section aria-labelledby="overview-heading" className="overview">
      <h2 id="overview-heading">Overview</h2>
      <ul className="overview-cards">
        <li>
          <Link to={ROUTES.connectedAgents}>
            <strong>{agents}</strong>
            <span>{agents === 0 ? 'No agents yet' : agents === 1 ? 'Connected agent' : 'Connected agents'}</span>
          </Link>
        </li>
        <li className={waiting > 0 ? 'attention' : undefined}>
          <Link to={ROUTES.approve}>
            <strong>{waiting}</strong>
            <span>{waiting === 1 ? 'Approval waiting' : 'Approvals waiting'}</span>
          </Link>
        </li>
        <li>
          <a href="#passkeys">
            <strong>{passkeys}</strong>
            <span>
              {passkeys === 1 ? 'Passkey' : 'Passkeys'} · 2-step {account.totpEnabled ? 'on' : 'off'}
            </span>
          </a>
        </li>
      </ul>
      {account.admin && account.consoleUrl !== null && (
        <a className="button" href={account.consoleUrl}>
          Open the admin console
        </a>
      )}
    </section>
  )
}

interface TwoStepSectionProps {
  enabled: boolean
  /** Coming back from the setup page. */
  justTurnedOn: boolean
  onChange: (enabled: boolean) => void
}

/** 2-step verification: on/off, and turning it off with a current code. */
function TwoStepSection({ enabled, justTurnedOn, onChange }: TwoStepSectionProps) {
  const [turningOff, setTurningOff] = useState(false)
  const [code, setCode] = useState('')
  const [busy, setBusy] = useState(false)
  const [notice, setNotice] = useState<Notice | undefined>(
    justTurnedOn && enabled ? { tone: 'success', text: '2-step verification is on' } : undefined,
  )

  async function handleTurnOff(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const digits = readCode(code)
    if (digits === null) {
      setNotice({ tone: 'error', text: CODE_MISSING })
      return
    }
    setBusy(true)
    try {
      await disableTotp(digits)
      setTurningOff(false)
      setNotice({ tone: 'success', text: '2-step verification is off' })
      onChange(false)
    } catch (err) {
      setNotice({ tone: 'error', text: messageOf(err) })
    } finally {
      setCode('')
      setBusy(false)
    }
  }

  return (
    <section aria-labelledby="two-step-heading">
      <h2 id="two-step-heading">2-step verification</h2>
      {notice !== undefined && <Alert tone={notice.tone}>{notice.text}</Alert>}
      {enabled ? (
        <>
          <p>
            <strong>On.</strong> After your password, you also enter a code from your authenticator app.
          </p>
          {turningOff ? (
            <form method="post" onSubmit={handleTurnOff} noValidate>
              <CodeField id="disable-code" label="Current code from your app" value={code} onChange={setCode} />
              <button type="submit" className="secondary" disabled={busy}>
                {busy ? 'Turning off…' : 'Turn off 2-step verification'}
              </button>
            </form>
          ) : (
            <button type="button" className="secondary" onClick={() => setTurningOff(true)}>
              Turn off
            </button>
          )}
        </>
      ) : (
        <p className="muted">
          Off. Add a code from your phone to your password login. <Link to={ROUTES.totpSetup}>Turn on</Link>
        </p>
      )}
    </section>
  )
}
