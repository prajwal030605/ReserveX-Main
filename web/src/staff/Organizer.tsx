import { useState, type FormEvent } from 'react'
import { ArrowRight, CalendarDays, ChevronRight, CircleCheck, FilePenLine, Plus, Send } from 'lucide-react'
import { Link, useLocation, useNavigate, useParams } from 'react-router'
import { categories, category, eventsPath, when, write, type EventItem, type Listing } from './api'
import { Back, Empty, Paged, Resource, Status, Title, useCommand } from './Workspace'
import { EventBanner, Performances } from './EventView'

export function EventList() {
  return <>
    <Title title="Your events"><Link className="action" to="/organizer/events/new"><Plus aria-hidden /> New event</Link></Title>
    <Paged<EventItem> path={eventsPath}>{items => items.length ? (
      <ul className="listing-list">
        {items.map(item => <li key={item.id}>
          <Link className="listing-row" to={eventsPath + '/' + item.id}>
            <span className="row-icon"><CalendarDays aria-hidden /></span>
            <div className="row-title">
              <span className="eyebrow">{category(item.category)}</span>
              <h2>{item.title}</h2>
              <p>{item.showCount} {item.showCount === 1 ? 'show' : 'shows'}
                {item.nextShow && item.timezone && ' · Next ' + when(item.nextShow, item.timezone)}</p>
            </div>
            <Status value={item.status} /><ChevronRight aria-hidden />
          </Link>
        </li>)}
      </ul>
    ) : <Empty title="No events yet">Create your first event, then add a venue and show times.</Empty>}</Paged>
  </>
}

function suggestSlug(title: string) {
  return title.toLowerCase().trim().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '')
}

function EventForm({ event, onCancel }: { event?: Listing, onCancel?: () => void }) {
  const [title, setTitle] = useState(event?.title ?? '')
  const [slug, setSlug] = useState(event?.slug)
  const navigate = useNavigate()
  const { busy, run, error } = useCommand()
  function save(e: FormEvent<HTMLFormElement>) {
    e.preventDefault()
    const body = { ...Object.fromEntries(new FormData(e.currentTarget)), version: event?.version }
    run(async () => {
      const saved = await write<Listing>(event ? eventsPath + '/' + event.id : eventsPath,
        body, event ? 'PATCH' : 'POST')
      navigate(eventsPath + '/' + saved.id, { replace: true, state: { message: 'Draft saved.' } })
    })
  }
  return (
    <form className="panel form-stack" onSubmit={save}>
      <label>Event title
        <input name="title" required maxLength={150} autoFocus={Boolean(event)} value={title} placeholder="Midnight Frequencies"
          onChange={e => setTitle(e.target.value)} />
      </label>
      <div className="two-fields">
        <label>Category
          <select name="category" required defaultValue={event?.category ?? ''}>
            <option value="" disabled>Choose a category</option>
            {Object.entries(categories).map(([value, label]) => <option value={value} key={value}>{label}</option>)}
          </select>
        </label>
        <label>Event URL name
          <input name="slug" required pattern="[a-z0-9]+(-[a-z0-9]+)*" maxLength={160}
            value={slug ?? suggestSlug(title)} placeholder="midnight-frequencies" onChange={e => setSlug(e.target.value)}
            title="Use lowercase letters, numbers and single hyphens." />
        </label>
      </div>
      <label>Description
        <textarea name="description" required maxLength={5000} rows={5} defaultValue={event?.description}
          placeholder="What can guests expect? Include the duration and any entry requirements." />
      </label>
      {error}
      <div className="tools">
        <button className="action" disabled={busy}>{busy ? 'Saving…' : 'Save draft'} <ArrowRight aria-hidden /></button>
        {onCancel && <button type="button" className="ghost" onClick={onCancel} disabled={busy}>Cancel</button>}
      </div>
    </form>
  )
}

export function NewEvent() {
  return <>
    <Back to="/organizer">All events</Back>
    <Title title="New event" />
    <div className="split">
      <EventForm />
      <aside className="panel next-steps">
        <h2>Before you submit</h2>
        <ol><li>Save your event details.</li><li>Add a venue and at least one show.</li><li>Check prices and submit for review.</li></ol>
        <p>Your draft stays private until you submit it.</p>
      </aside>
    </div>
  </>
}

export function OrganizerDetail() {
  const { id } = useParams()
  return <>
    <Back to="/organizer">All events</Back>
    <Resource<Listing> path={eventsPath + '/' + id}>{event => <Draft event={event} />}</Resource>
  </>
}

function Draft({ event }: { event: Listing }) {
  const [editing, setEditing] = useState(false)
  const { state, pathname } = useLocation()
  const navigate = useNavigate()
  const { busy, run, error } = useCommand()
  const draft = event.status === 'DRAFT'
  const rejected = event.status === 'REJECTED'
  function submit() {
    run(async () => {
      await write(pathname + '/submit', { version: event.version })
      navigate(pathname, { replace: true })
    })
  }
  return <>
    {state?.message && <p className="saved" role="status"><CircleCheck aria-hidden /> {state.message}</p>}
    <EventBanner event={event} />
    <div className="split">
      <section className="shows">
        {editing && <div className="edit-form"><h2>Edit event</h2>
          <EventForm event={event} onCancel={() => setEditing(false)} /></div>}
        <Performances event={event} edit={draft && !editing && !busy} operations={event.status === 'APPROVED' || event.status === 'ARCHIVED'} />
      </section>
      <aside className="panel next-steps">
        <h2>{draft ? 'Ready for review?' : rejected ? 'Changes requested' : event.status === 'REVIEW'
          ? 'Review in progress' : event.status === 'APPROVED' ? 'Shows published' : 'Archived'}</h2>
        {event.reviewNote && <div className="feedback">
          <b>{draft || event.status === 'REVIEW' ? 'Previous feedback' : 'Admin feedback'}</b>
          <p>{event.reviewNote}</p>
        </div>}
        {rejected && <p>Save a revised draft to edit shows and resubmit.</p>}
        {draft && <p>{event.shows.length
          ? 'Check all show times and prices. Submitting locks this event while an admin reviews it.'
          : 'Add at least one show before sending your event to an admin.'}</p>}
        {event.status === 'REVIEW' && <p>You can edit this event again if an admin requests changes.</p>}
        {event.status === 'APPROVED' && <p>All scheduled shows are published. Create a new draft for a different listing.</p>}
        {error}
        {!editing && draft && <button className="action" disabled={busy || !event.shows.length} onClick={submit}>
          <Send aria-hidden /> {busy ? 'Submitting…' : event.reviewNote ? 'Resubmit for review' : 'Submit for review'}
        </button>}
        {!editing && (draft || rejected) && <button className={rejected ? 'action' : 'ghost'} disabled={busy}
          onClick={() => setEditing(true)}><FilePenLine aria-hidden /> {rejected ? 'Revise draft' : 'Edit details'}</button>}
      </aside>
    </div>
  </>
}
