import { useState } from 'react'
import { ArrowRight, CircleCheck, MessageSquareText, Send, ShieldCheck } from 'lucide-react'
import { Link, useNavigate, useParams } from 'react-router'
import { category, reviewsPath, write, type Pending, type Preview } from './api'
import { Back, Empty, Paged, Refresh, Resource, Title, useCommand } from './Workspace'
import { EventBanner, Performances } from './EventView'

export function Queue() {
  return <>
    <Title title="Review queue"><Refresh /></Title>
    <Paged<Pending> path={reviewsPath}>{items => items.length ? (
      <ul className="listing-list">
        {items.map(item => <li key={item.id}>
          <Link className="listing-row" to={reviewsPath + '/' + item.id}>
            <span className="row-icon"><ShieldCheck aria-hidden /></span>
            <div className="row-title">
              <span className="eyebrow">{category(item.category)}</span>
              <h2>{item.title}</h2>
              <p>{item.organizer} · {item.showCount} {item.showCount === 1 ? 'show' : 'shows'}</p>
            </div>
            <span className="nav-link">Review</span><ArrowRight aria-hidden />
          </Link>
        </li>)}
      </ul>
    ) : <Empty title="All caught up">Submitted events will appear here for review.</Empty>}</Paged>
  </>
}

export function ReviewPage() {
  const { id } = useParams()
  return <>
    <Back to={reviewsPath}>Review queue</Back>
    <Resource<Preview> path={reviewsPath + '/' + id}>{data => <>
      <EventBanner event={data.event} organizer={data.organizer} />
      <div className="split">
        <section className="shows">
          <Performances event={data.event} conflicts={data.conflictShowIds} />
        </section>
        <Decision data={data} />
      </div>
    </>}</Resource>
  </>
}

function Decision({ data }: { data: Preview }) {
  const { event, organizerActive, ownEvent, conflictShowIds } = data
  const [reason, setReason] = useState('')
  const [decision, setDecision] = useState<'APPROVE' | 'REJECT'>()
  const { busy, run, error } = useCommand()
  const navigate = useNavigate()
  const approved = event.status === 'APPROVED'
  const conflict = conflictShowIds.length > 0
  if (event.status !== 'REVIEW') {
    return <aside className="panel next-steps">
      <h2>{approved ? 'Event published' : 'Sent back for changes'}</h2>
      <p>{event.reviewNote}</p>
      <Link to={reviewsPath} className="ghost">Back to queue <ArrowRight aria-hidden /></Link>
    </aside>
  }
  if (ownEvent) return <aside className="panel next-steps">
    <h2>Another reviewer needed</h2><p>You cannot review your own event.</p>
  </aside>

  function confirm() {
    if (!reason.trim() || !decision) return
    run(async () => {
      const path = reviewsPath + '/' + event.id
      await write(path + '/review', { decision, version: event.version, reason: reason.trim() })
      navigate(path, { replace: true })
    })
  }
  return (
    <aside className="panel next-steps">
      <h2>Review decision</h2>
      {event.reviewNote && <div className="feedback"><b>Previous feedback</b><p>{event.reviewNote}</p></div>}
      {conflict && <p className="warning">Request a new time for the conflicting show.</p>}
      {!organizerActive && <p className="warning">The organizer is inactive. Approval is unavailable.</p>}
      <label>Reason for decision
        <textarea required rows={4} value={reason} maxLength={1000} disabled={busy}
          placeholder="Tell the organizer what you checked or what needs to change."
          onChange={e => { setReason(e.target.value); setDecision(undefined) }} />
      </label>
      {error}
      {!decision ? <>
        <button className="action" disabled={conflict || !organizerActive || !reason.trim()}
          onClick={() => setDecision('APPROVE')}><CircleCheck aria-hidden /> Approve</button>
        <button className="ghost" disabled={!reason.trim()} onClick={() => setDecision('REJECT')}>
          <MessageSquareText aria-hidden /> Request changes
        </button>
      </> : <>
        <p role="status">{decision === 'APPROVE'
          ? 'This publishes every show together. You cannot undo this decision here.'
          : 'The organizer will receive this reason and can revise the draft.'}</p>
        <button className="action" disabled={busy} onClick={confirm}>
          <Send aria-hidden /> {busy ? 'Saving…' : decision === 'APPROVE' ? 'Confirm publication' : 'Confirm rejection'}
        </button>
        <button className="ghost" disabled={busy} onClick={() => setDecision(undefined)}>Cancel</button>
      </>}
    </aside>
  )
}
