import { useEffect, useState, type FormEvent } from 'react'
import { Armchair, ArrowRight, CircleCheck, Plus, Trash2 } from 'lucide-react'
import { Link, useLocation, useNavigate } from 'react-router'
import { read, venuesPath, write, type Page, type Position, type Venue, type VenueItem } from './api'
import { Empty, Paged, Problem, Resource, Title, useCommand } from './Workspace'

type Row = { section: string, label: string, count: string, aisle: string }
type Section = { name: string, seats: Position[] }
const initial = { section: 'Main', label: 'A', count: '10', aisle: '5' }

// Keep both sides of the aisle recognizable even when a narrow screen wraps the row.
function groupedRows(section: Section) {
  const rows = new Map<string, Map<number, Position[]>>()
  for (const seat of section.seats) {
    const row = rows.get(seat.rowLabel) ?? new Map<number, Position[]>()
    const group = row.get(seat.segment) ?? []
    group.push(seat)
    row.set(seat.segment, group)
    rows.set(seat.rowLabel, row)
  }
  return [...rows]
}

function layout(rows: Row[], wheelchair: string[]) {
  const labels = new Set<string>()
  const sections: Section[] = []
  for (const [index, row] of rows.entries()) {
    const count = Number(row.count)
    const aisle = Number(row.aisle)
    const label = row.label.trim().toUpperCase()
    if (!row.section.trim() || !/^[A-Z]{1,8}$/.test(label)) return 'Enter a section and a row of one to eight letters.'
    if (labels.has(label)) return 'Duplicate seat ' + label + '1. Use a different row label.'
    labels.add(label)
    if (!Number.isInteger(count) || count < 1 || count > 100) return 'Use between 1 and 100 seats in a row.'
    if (!Number.isInteger(aisle) || aisle < 0 || aisle >= count) return 'Place the aisle between two seats or leave it blank.'
    let section = sections.find(s => s.name.toLowerCase() === row.section.trim().toLowerCase())
    if (!section) {
      section = { name: row.section.trim(), seats: [] }
      sections.push(section)
    }
    for (let seatNo = 1; seatNo <= count; seatNo++) {
      const across = aisle > 0 && seatNo > aisle
      section.seats.push({
        rowLabel: label, seatNo, x: seatNo + Number(across), y: index + 1,
        segment: across ? 2 : 1, accessible: wheelchair.includes(label + seatNo),
      })
    }
  }
  return sections
}

export function SeatChoices({ sections, selected, onChange, mode }: {
  sections: Section[], selected: string[], onChange: (choices: string[]) => void, mode: 'Wheelchair' | 'Block'
}) {
  return <div className="seat-choice">
    {sections.map(section => <fieldset key={section.name}>
      <legend>{section.name}</legend>
      {groupedRows(section).map(([row, groups]) => (
        <div className="seat-row" key={row}>
          {[...groups].map(([segment, seats], i) => (
            <div className="seat-group" role="group" aria-label={'Row ' + row + ', group ' + (i + 1)} key={segment}>
              {seats.map(seat => {
                const label = row + seat.seatNo
                const checked = selected.includes(label)
                return <button key={label} type="button" aria-pressed={checked}
                  aria-label={mode + ' ' + label + (mode === 'Block' && seat.accessible ? ', wheelchair space' : '')}
                  onClick={() => onChange(checked ? selected.filter(s => s !== label) : [...selected, label])}>
                  {label}{checked && <CircleCheck aria-hidden />}
                </button>
              })}
            </div>
          ))}
        </div>
      ))}
    </fieldset>)}
  </div>
}

export function Venues() {
  const { state } = useLocation()
  const [selected, setSelected] = useState<string>()
  if (selected) {
    const close = () => setSelected(undefined)
    return <>
      <button className="nav-link back" onClick={close}>All venues</button>
      {selected === 'new' ? <VenueForm /> : (
        <Resource<Venue> path={venuesPath + '/' + selected}>{venue => <VenueForm venue={venue} />}</Resource>
      )}
    </>
  }
  return <>
    <Title title="Venues"><button className="action" onClick={() => setSelected('new')}><Plus aria-hidden /> New venue</button></Title>
    {state?.message && <p className="saved" role="status"><CircleCheck aria-hidden /> {state.message}</p>}
    <Paged<VenueItem> path={venuesPath}>{items => items.length ? <ul className="listing-list">
      {items.map(item => <li key={item.id}>
        <button className="listing-row" onClick={() => setSelected(item.id)}>
          <span className="row-icon"><Armchair aria-hidden /></span>
          <div className="row-title"><h2>{item.name}</h2><p>{item.city}</p></div>
          <span className="nav-link">View venue</span><ArrowRight aria-hidden />
        </button>
      </li>)}
    </ul> : <Empty title="No venues yet">Create a venue and add its seating layout.</Empty>}</Paged>
  </>
}

function VenueForm({ venue }: { venue?: Venue }) {
  const [rows, setRows] = useState<Row[]>([initial])
  const [wheelchair, setWheelchair] = useState<string[]>([])
  const [replace, setReplace] = useState(!venue)
  const { run, busy, error } = useCommand()
  const navigate = useNavigate()
  const preview = layout(rows, wheelchair)
  function save(e: FormEvent<HTMLFormElement>) {
    e.preventDefault()
    const input = { ...Object.fromEntries(new FormData(e.currentTarget)),
      timezone: venue?.timezone ?? 'Asia/Kolkata', sections: replace ? preview : undefined }
    run(async () => {
      await write(venue ? venuesPath + '/' + venue.id : venuesPath, input, venue ? 'PATCH' : 'POST')
      navigate(venuesPath, { replace: true, state: { message: 'Venue saved.' } })
    })
  }
  function change(index: number, field: keyof Row, value: string) {
    setRows(rows.map((row, n) => n === index ? { ...row, [field]: value } : row))
  }
  return <>
    <Title title={venue?.name ?? 'New venue'} />
    <form className="form-stack" onSubmit={save}>
      <section className="panel form-stack">
        <div className="two-fields">
          <label>Venue name<input name="name" defaultValue={venue?.name} required maxLength={150} /></label>
          <label>City<input name="city" defaultValue={venue?.city ?? 'Delhi'} required maxLength={100} /></label>
        </div>
        <label>Street address<input name="address" defaultValue={venue?.address} maxLength={300} required /></label>
        <p>Venue time zone · {venue?.timezone ?? 'Asia/Kolkata'}</p>
      </section>
      {venue && !replace ? <section className="panel form-stack">
        <h2>Seating layout</h2>
        {venue.sections.map(area => <div key={area.id}>
          <h3>{area.name} · {area.seats.length} seats</h3>
          <p>{area.seats.map(s => s.label + (s.accessible ? ' (wheelchair)' : '')).join(', ')}</p>
        </div>)}
        <p>Only unused layouts can be replaced. Create a new venue if a show already uses these seats.</p>
        <button className="ghost" type="button" onClick={() => setReplace(true)}>Replace layout</button>
      </section> : <>
        <section className="panel form-stack">
          <h2>Rows and sections</h2>
          <p>Use the same section name to group rows. Numbering starts at 1. Leave the aisle blank for a continuous row.</p>
          {rows.map((row, i) => <div key={i} className="row-input">
            <label>Section<input value={row.section} maxLength={80} required onChange={e => change(i, 'section', e.target.value)} /></label>
            <label>Row<input value={row.label} maxLength={8} required onChange={e => change(i, 'label', e.target.value.toUpperCase())} /></label>
            <label>Seats<input value={row.count} type="number" min="1" max="100" required onChange={e => change(i, 'count', e.target.value)} /></label>
            <label>Aisle after<input value={row.aisle} type="number" min="0" onChange={e => change(i, 'aisle', e.target.value)} /></label>
            <button className="ghost" type="button" disabled={rows.length === 1} aria-label={'Remove row ' + row.label}
              onClick={() => setRows(rows.filter((_, n) => i !== n))}><Trash2 aria-hidden /></button>
          </div>)}
          <div className="tools">
            <button className="ghost" type="button" onClick={() => setRows([...rows, { ...rows[rows.length - 1],
              label: rows.length < 26 ? String.fromCharCode(65 + rows.length) : '' }])}><Plus aria-hidden /> Add row</button>
            {venue && <button type="button" className="nav-link" onClick={() => setReplace(false)}>Keep current layout</button>}
          </div>
        </section>
        <section className="panel form-stack">
          <h2>Layout preview</h2>
          {typeof preview === 'string' ? <p className="warning" role="alert">{preview}</p> : <>
            <p>Select wheelchair spaces. Extra gaps mark the aisles.</p>
            <SeatChoices sections={preview} selected={wheelchair} onChange={setWheelchair} mode="Wheelchair" />
          </>}
        </section>
      </>}
      {error}
      <div className="tools">
        <button className="action" disabled={busy || (replace && typeof preview === 'string')}>{busy ? 'Saving…' : 'Save venue'}</button>
      </div>
    </form>
  </>
}

export function VenuePicker({ initialId, children }: {
  initialId?: string, children: (venue: Venue) => React.ReactNode
}) {
  const [items, setItems] = useState<VenueItem[]>()
  const [error, setError] = useState<unknown>()
  const [choice, setChoice] = useState(initialId)
  useEffect(() => {
    let active = true
    async function load() {
      let cursor: string | null = null
      const all: VenueItem[] = []
      do {
        const page: Page<VenueItem> = await read(venuesPath + '?limit=100' + (cursor ? '&cursor=' + cursor : ''))
        all.push(...page.items)
        cursor = page.nextCursor
      } while (cursor && active)
      if (active) setItems(all)
    }
    load().catch(failure => { if (active) setError(failure) })
    return () => { active = false }
  }, [])
  if (error) return <Problem error={error} retry={() => window.location.reload()} />
  if (!items) return <p role="status">Loading venues…</p>
  if (!items.length) return <Empty title="Create a venue first">
    <Link className="nav-link" to="/organizer/venues">Manage venues <ArrowRight aria-hidden /></Link>
  </Empty>
  const id = choice ?? items[0].id
  return <>
    <label>Venue<select value={id} onChange={e => setChoice(e.target.value)}>
      {items.map(item => <option key={item.id} value={item.id}>{item.name} · {item.city}</option>)}
    </select></label>
    <Resource<Venue> key={id} path={venuesPath + '/' + id}>{children}</Resource>
  </>
}
