import { useState, type FormEvent } from 'react'
import { useNavigate, useParams, useSearchParams } from 'react-router'
import { eventsPath, write, type Listing, type Show, type Venue } from './api'
import { Back, Resource, Title, useCommand } from './Workspace'
import { SeatChoices, VenuePicker } from './Venues'

// Keep the wall time in the venue's zone, even when the laptop is set to another country.
function localTime(utc: string, timeZone: string) {
  const parts = new Intl.DateTimeFormat('en-GB', {
    timeZone, year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
  }).formatToParts(new Date(utc))
  const field = (kind: string) => parts.find(p => p.type === kind)?.value
  return field('year') + '-' + field('month') + '-' + field('day') + 'T' + field('hour') + ':' + field('minute')
}

function instant(input: string, zone: string) {
  const wall = Date.parse(input + 'Z')
  const rendered = localTime(new Date(wall).toISOString(), zone)
  const result = new Date(wall + (wall - Date.parse(rendered + 'Z'))).toISOString()
  return localTime(result, zone) === input ? result : ''
}

function paise(value: string) {
  const [whole, fraction = ''] = value.split('.')
  const amount = Number(whole + fraction.padEnd(2, '0'))
  return /^[0-9]+([.][0-9]{1,2})?$/.test(value) && Number.isSafeInteger(amount) && amount > 0 ? amount : 0
}

export function Schedule() {
  const { id } = useParams()
  const [query] = useSearchParams()
  const edit = query.get('edit')
  return <>
    <Back to={eventsPath + '/' + id}>Event details</Back>
    <Title title={edit ? 'Edit show' : 'Add show'} />
    <Resource<Listing> path={eventsPath + '/' + id}>{event => {
      const show = event.shows.find(s => s.id === edit)
      if (edit && !show) return <p role="alert">Choose a show from this event.</p>
      if (event.status !== 'DRAFT') return <p role="alert">Only draft events can change their shows.</p>
      return <div className="panel form-stack">
        <h2>{event.title}</h2>
        <VenuePicker initialId={show?.venueId}>
          {venue => <ShowForm venue={venue} event={event} show={show} />}
        </VenuePicker>
      </div>
    }}</Resource>
  </>
}

function ShowForm({ event, venue, show }: { event: Listing, venue: Venue, show?: Show }) {
  const existing = show?.venueId === venue.id ? show.seats : []
  const zone = venue.timezone
  const [blocked, setBlocked] = useState(existing.filter(s => s.blocked).map(s => s.label))
  const [warning, setWarning] = useState('')
  const { busy, run, error } = useCommand()
  const navigate = useNavigate()
  const labels = { startsAt: 'Show starts', endsAt: 'Show ends', salesOpenAt: 'Sales open', salesCloseAt: 'Sales close' }
  const fields = Object.keys(labels) as (keyof typeof labels)[]
  const eventPath = eventsPath + '/' + event.id

  function save(e: FormEvent<HTMLFormElement>) {
    e.preventDefault()
    const input = new FormData(e.currentTarget)
    const times = Object.fromEntries(fields.map(key => [key, instant(String(input.get(key)), zone)]))
    if (Object.values(times).some(value => !value)) return setWarning('Check the times for this venue.')
    if (times.startsAt >= times.endsAt) return setWarning('End the performance after it starts.')
    if (times.salesOpenAt >= times.salesCloseAt || Date.parse(times.salesCloseAt) > Date.parse(times.startsAt) - 300000) {
      return setWarning('Open sales before closing them. Close at least five minutes before the show starts.')
    }
    const sectionPrices = venue.sections.map(s => ({ sectionId: s.id, pricePaise: paise(String(input.get(s.id))) }))
    if (sectionPrices.some(p => !p.pricePaise)) return setWarning('Enter a positive price with at most two decimal places.')
    const blockedSeatIds = venue.sections.flatMap(s => s.seats).filter(s => blocked.includes(s.label)).map(s => s.id)
    const data = { version: event.version, venueId: venue.id, ...times, sectionPrices, blockedSeatIds }
    setWarning('')
    run(async () => {
      await write(show ? '/organizer/shows/' + show.id : eventPath + '/shows', data, show ? 'PATCH' : 'POST')
      navigate(eventPath, { replace: true, state: { message: 'Show saved.' } })
    })
  }
  return (
    <form className="form-stack" onSubmit={save}>
      <p>Local time · {zone}. Close sales at least five minutes before the start.</p>
      <div className="two-fields">
        {fields.map(key => <label key={key}>{labels[key]}
          <input required type="datetime-local" name={key}
            defaultValue={show ? localTime(show[key], zone) : ''} />
        </label>)}
      </div>
      <h3>Section prices</h3>
      <div className="two-fields">
        {venue.sections.map(section => {
          const amount = existing.find(s => s.sectionId === section.id)?.pricePaise
          return <label key={section.id}>{section.name} (₹)
            <input required name={section.id} inputMode="decimal" placeholder="0.00"
              defaultValue={amount ? (amount / 100).toFixed(2) : ''} />
          </label>
        })}
      </div>
      <details>
        <summary>Block seats for this show · {blocked.length} blocked</summary>
        <p>Selected seats will be unavailable for this performance only.</p>
        <SeatChoices sections={venue.sections} selected={blocked} onChange={setBlocked} mode="Block" />
      </details>
      {warning ? <p className="warning" role="alert">{warning}</p> : error}
      <div className="tools"><button className="action" disabled={busy}>{busy ? 'Saving…' : 'Save show'}</button></div>
    </form>
  )
}
