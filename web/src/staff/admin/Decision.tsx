import { useId, useRef, useState, type FormEvent } from 'react'
import { useOutletContext } from 'react-router'
import { AccountError, getProfile, refreshToken, request, type Profile } from '../../account/api'

type Props = {
  label: string, confirmation: string, target: string, impact: string, path: string, success: string,
  status?: 'ACTIVE' | 'SUSPENDED', done: (message: string) => void,
}

// Keep the same command key across a lost reply and a reload in this tab.
// Storage contains a digest and a random key. The reason stays out of browser storage.
async function pendingKey(actor: string, path: string, body: string, fallback: string) {
  const bytes = new TextEncoder().encode(JSON.stringify([actor, path, body]))
  const digest = await crypto.subtle.digest('SHA-256', bytes)
  const slot = 'reservex.retry.' + Array.from(new Uint8Array(digest), b => b.toString(16).padStart(2, '0')).join('')
  try {
    const key = sessionStorage.getItem(slot) || fallback
    sessionStorage.setItem(slot, key)
    return { key, clear: () => sessionStorage.removeItem(slot) }
  } catch {
    return { key: fallback, clear: () => {} }
  }
}

export function Decision({ label, confirmation, target, impact, path, success, status, done }: Props) {
  const title = useId()
  const actor = useOutletContext<Profile>()
  const dialog = useRef<HTMLDialogElement>(null)
  const pending = useRef<{ body: string, key: string } | null>(null)
  const running = useRef(false)
  const [busy, setBusy] = useState(false)
  const [reason, setReason] = useState('')
  const [error, setError] = useState('')

  async function submit(event: FormEvent) {
    event.preventDefault()
    if (!reason.trim() || running.current) return
    running.current = true
    setBusy(true)
    setError('')
    try {
      const token = await refreshToken()
      if ((await getProfile('ADMIN')).id !== actor.id) {
        setError('The signed-in account changed. Reload this page before continuing.')
        return
      }
      const body = JSON.stringify(status ? { status, reason: reason.trim() } : { confirm: true, reason: reason.trim() })
      if (pending.current?.body !== body) pending.current = { body, key: crypto.randomUUID() }
      const attempt = await pendingKey(actor.id, path, body, pending.current.key)
      const response = await request(path, {
        method: status ? 'PATCH' : 'POST', body,
        headers: { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': token, 'Idempotency-Key': attempt.key },
      })
      if (response.status !== (status ? 204 : 202)) throw new Error('Unexpected result')
      if (!status) {
        const receipt = await response.json()
        if (receipt.status !== 'ACCEPTED' || receipt.id !== path.split('/').at(-2)) throw new Error('Unknown receipt')
      }
      attempt.clear()
      dialog.current?.close()
      done(success)
    } catch (failure) {
      setError(failure instanceof AccountError ? failure.message :
        'Couldn’t verify the result. Refresh the list to check, or confirm the same request to retry.')
    } finally {
      running.current = false
      setBusy(false)
    }
  }

  return <>
    <button type="button" className="ghost" onClick={() => dialog.current?.showModal()}>{label}</button>
    <dialog className="ops-dialog" ref={dialog} aria-labelledby={title}
      onCancel={event => { if (busy) event.preventDefault() }}>
      <form className="form-stack" onSubmit={submit}>
        <div><h2 id={title}>{label}?</h2><strong>{target}</strong></div>
        <p>{impact}</p>
        <label>Reason
          <textarea value={reason} required maxLength={300} rows={3} disabled={busy}
            placeholder="Briefly explain the decision. Omit private details."
            onChange={e => { setReason(e.target.value); setError('') }} />
        </label>
        {error && <p role="alert" className="warning">{error}</p>}
        <div className="tools">
          <button type="button" className="ghost" disabled={busy} onClick={() => dialog.current?.close()}>Go back</button>
          <button className={'action' + (status === 'SUSPENDED' || path.endsWith('/cancel') ? ' danger' : '')}
            disabled={!reason.trim() || busy}>{busy ? 'Submitting…' : confirmation}</button>
        </div>
      </form>
    </dialog>
  </>
}
