import { useState, type FormEvent } from 'react'
import { ArrowRight, CircleAlert, CircleCheck, Eye, EyeOff, LockKeyhole, Mail, UserRound } from 'lucide-react'
import { useLocation, useNavigate, useSearchParams } from 'react-router'
import * as api from './api'
import { authLink, destination } from './destination'
import { portfolio } from '../portfolio'
import poster from './delhi.svg'

export function AuthPage({ register }: { register: boolean }) {
  const navigate = useNavigate()
  const [params] = useSearchParams()
  const { state } = useLocation()
  const next = destination(params.get('next'))
  const [visible, setVisible] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (busy) return
    const fields = new FormData(event.currentTarget)
    const email = String(fields.get('email')).trim()
    const password = String(fields.get('password'))
    const displayName = String(fields.get('displayName')).trim()
    if (register && !displayName) {
      setError('Enter a display name.')
      return
    }
    if (portfolio && register && !email.toLowerCase().endsWith('@example.test')) {
      setError(api.demoAddress)
      return
    }
    setBusy(true)
    setError('')
    try {
      if (register) {
        await api.register({ displayName, email, password })
        navigate(authLink('login', next), { replace: true, state: { created: true, email } })
      } else {
        await api.login({ email, password })
        navigate(next, { replace: true })
      }
    } catch (failure) {
      setError(api.explain(failure))
    } finally {
      setBusy(false)
    }
  }

  const action = register ? 'Create account' : 'Sign in'
  return (
    <main className="@container mx-auto max-w-[1060px] px-4 py-6 sm:px-8 md:py-12 lg:py-16">
      <title>{action + ' · ReserveX'}</title>
      <div className="ticket grid rounded-xl border border-line bg-white @2xl:grid-cols-[44%_1fr]">
        <div className="relative h-32 overflow-hidden bg-tint @2xl:h-auto">
          <img className="absolute h-full w-full object-cover object-[center_57%]" src={poster} alt="" />
        </div>
        <div className="my-auto min-w-0 p-5 @lg:p-8 @4xl:p-14">
          <h1 className="text-[2rem] leading-tight font-bold tracking-[-0.045em] @4xl:text-5xl">
            {register ? 'Create account' : 'Welcome back'}
          </h1>
          <p className="mt-2 text-secondary">
            {!register ? 'Sign in to your ReserveX account.'
              : portfolio ? 'Use a fictional name, an @example.test address and a password unique to this demo. No payment details are needed.'
              : 'Use fictional details for this local demo.'}
          </p>
          {!register && state?.created && !error && (
            <p role="status" className="notice text-success">
              <CircleCheck aria-hidden="true" /> Account created. Sign in to continue.
            </p>
          )}
          {!register && state?.signedOut && !error && (
            <p role="status" className="notice text-success"><CircleCheck aria-hidden="true" /> You’re signed out.</p>
          )}
          <form className="mt-6 grid gap-5" onSubmit={submit}>
            {register && (
              <div>
                <label htmlFor="displayName">Display name</label>
                <div className="field">
                  <UserRound aria-hidden="true" />
                  <input id="displayName" name="displayName" autoComplete="nickname" placeholder="Alex Sharma"
                    maxLength={80} required />
                </div>
              </div>
            )}
            <div>
              <label htmlFor="email">Email address</label>
              <div className="field">
                <Mail aria-hidden="true" />
                <input type="email" id="email" name="email" autoComplete="username" placeholder="you@example.test"
                  maxLength={254} defaultValue={register ? '' : state?.email ?? ''} required />
              </div>
            </div>
            <div>
              <label htmlFor="password">Password</label>
              <div className="field">
                <LockKeyhole aria-hidden="true" />
                <input type={visible ? 'text' : 'password'} id="password" name="password"
                  autoComplete={register ? 'new-password' : 'current-password'}
                  placeholder={register ? 'Create a password' : 'Enter your password'}
                  minLength={register ? 15 : undefined} maxLength={128}
                  aria-describedby={register ? 'length' : undefined} required />
                <button type="button" className="grid size-11 shrink-0 place-items-center rounded-lg"
                  aria-label={visible ? 'Hide password' : 'Show password'} onClick={() => setVisible(!visible)}>
                  {visible ? <EyeOff aria-hidden="true" /> : <Eye aria-hidden="true" />}
                </button>
              </div>
              {register && <p className="mt-2 text-sm text-secondary" id="length">Use 15–128 characters.</p>}
            </div>
            {error && <p className="notice text-error" role="alert"><CircleAlert aria-hidden="true" />{error}</p>}
            <button className="primary-action" type="submit" disabled={busy}>
              {busy ? (register ? 'Creating account…' : 'Signing in…') : action}
              <ArrowRight size={19} aria-hidden="true" />
            </button>
          </form>
        </div>
      </div>
    </main>
  )
}
