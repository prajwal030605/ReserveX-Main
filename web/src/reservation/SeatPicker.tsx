import { useEffect, useState, type KeyboardEvent } from 'react'
import { Accessibility, Ban, Check, Clock3, Minus, Plus, X } from 'lucide-react'
import { price } from '../catalog'
import type { Seat } from './api'

const names = { AVAILABLE: 'Available', HELD: 'Held', BOOKED: 'Booked', BLOCKED: 'Blocked', SELECTED: 'Selected' }
const symbols = { AVAILABLE: null, HELD: Clock3, BOOKED: X, BLOCKED: Ban, SELECTED: Check }

function groupBy<T>(items: T[], key: (item: T) => string) {
  const groups = new Map<string, T[]>()
  for (const item of items) {
    const id = key(item)
    if (!groups.has(id)) groups.set(id, [])
    groups.get(id)!.push(item)
  }
  return [...groups.values()]
}

function rowsFor(seats: Seat[]) {
  return groupBy(seats, s => s.rowLabel)
    .map(row => row.sort((a, b) => a.x - b.x))
    .sort((a, b) => a[0].y - b[0].y)
}

function prices(seats: Seat[]) {
  const range = seats.map(s => s.pricePaise)
  const min = Math.min(...range)
  const max = Math.max(...range)
  return price(min) + (min === max ? '' : ' – ' + price(max))
}

type Props = {
  seats: Seat[], chosen: Seat[], locked: boolean, toggle: (seat: Seat) => void,
}

export function SeatPicker({ seats, chosen, locked, toggle }: Props) {
  const [map, setMap] = useState(() => window.matchMedia('(min-width: 768px)').matches)
  const [size, setSize] = useState(48)
  const [section, setSection] = useState('')
  const [row, setRow] = useState('')
  const [current, setCurrent] = useState('')
  const sections = groupBy(seats, s => s.sectionName)
  const visible = sections.find(group => group[0].sectionName === section) ?? sections[0]
  const rows = rowsFor(visible)
  const list = rows.find(group => group[0].rowLabel === row) ?? rows[0]
  const allRows = sections.flatMap(rowsFor)
  const tabStop = seats.some(s => s.id === current) ? current : allRows[0][0].id

  useEffect(() => {
    function keepVisible() {
      if (document.activeElement?.matches('.seat')) {
        document.activeElement.scrollIntoView({ block: 'nearest', inline: 'nearest' })
      }
    }
    window.addEventListener('resize', keepVisible)
    return () => window.removeEventListener('resize', keepVisible)
  }, [])

  function move(event: KeyboardEvent<HTMLButtonElement>, seat: Seat, line: Seat[]) {
    const index = line.indexOf(seat)
    let next: Seat | undefined
    switch (event.key) {
      case 'ArrowLeft': next = line[index - 1]; break
      case 'ArrowRight': next = line[index + 1]; break
      case 'Home': next = line[0]; break
      case 'End': next = line.at(-1); break
      case 'ArrowUp':
      case 'ArrowDown': {
        const target = allRows[allRows.indexOf(line) + (event.key === 'ArrowUp' ? -1 : 1)]
        next = target?.reduce((a, b) => Math.abs(b.x - seat.x) < Math.abs(a.x - seat.x) ? b : a)
        break
      }
      default: return
    }
    event.preventDefault()
    if (next) document.getElementById('seat-' + next.id)?.focus()
  }

  function control(s: Seat, line: Seat[]) {
    const selected = chosen.some(item => item.id === s.id)
    const state = selected ? 'SELECTED' : s.state
    const Icon = symbols[state]
    const blocked = locked || s.state !== 'AVAILABLE'
    const name = s.sectionName + ' ' + s.label + ', ' + price(s.pricePaise) + ', ' + names[state]
      + (s.accessible ? ', Wheelchair space' : '')
    return <button className="seat" id={'seat-' + s.id} data-state={state} aria-label={name} title={name}
      aria-pressed={selected} aria-disabled={blocked} onClick={() => !blocked && toggle(s)}
      tabIndex={!map || tabStop === s.id ? 0 : -1} onFocus={event => {
        setCurrent(s.id)
        if (event.target.matches(':focus-visible')) event.target.scrollIntoView({ block: 'nearest', inline: 'nearest' })
      }}
      onKeyDown={event => map && move(event, s, line)}>
      <span aria-hidden className="seat-symbol">{Icon && <Icon />}{s.accessible && <Accessibility />}</span>
      <span>{map ? s.seatNo : s.label}</span>
      {!map && <><span className="ml-auto">{price(s.pricePaise)}</span><span>{names[state]}</span></>}
    </button>
  }

  function renderRow(line: Seat[]) {
    return <div key={line[0].id} className="seat-line" role={map ? 'row' : 'group'}
      aria-label={line[0].sectionName + ' row ' + line[0].rowLabel}>
      {map && <span role="rowheader">{line[0].rowLabel}</span>}
      {line.map((s, i) => {
        const prev = line[i - 1]
        const aisle = prev && (s.segment !== prev.segment || s.x > prev.x + 1)
        return <div key={s.id} role={map ? 'gridcell' : undefined} className={aisle ? 'after-aisle' : undefined}>
          {!map && aisle && <div className="seat-aisle">Aisle</div>}
          {control(s, line)}
        </div>
      })}
    </div>
  }

  return <>
    <div className="seat-tools">
      <h1>Choose seats</h1>
      <div className="seat-switch">
        <button aria-pressed={map} onClick={() => setMap(true)}>Map</button>
        <button aria-pressed={!map} onClick={() => setMap(false)}>List</button>
      </div>
      {map && <div className="seat-zoom">
        <button aria-label="Zoom out" disabled={size <= 44} onClick={() => setSize(size - 4)}><Minus aria-hidden /></button>
        <button aria-label="Zoom in" disabled={size >= 64} onClick={() => setSize(size + 4)}><Plus aria-hidden /></button>
      </div>}
    </div>
    <p className="seat-help">Choose up to 6 seats. Your 5 minutes start when the server confirms your hold.</p>
    {map ? <>
      <div className="seat-pan">
        <div className="seat-map" style={{ '--side': size + 'px' } as React.CSSProperties}>
          <div className="stage">Stage</div>
          <div role="grid" aria-label="Seat map">
            {sections.map(group => <div key={group[0].id} role="rowgroup" aria-label={group[0].sectionName}>
              <div role="row"><div role="rowheader"><h2>{group[0].sectionName} · {prices(group)}</h2></div></div>
              {allRows.filter(line => line[0].sectionName === group[0].sectionName).map(renderRow)}
            </div>)}
          </div>
        </div>
      </div>
      <ul className="seat-legend">
        {Object.entries(symbols).map(([key, Icon]) => <li key={key}>
          <span data-state={key}>{Icon ? <Icon aria-hidden /> : '1'}</span>{names[key as keyof typeof names]}
        </li>)}
        <li><Accessibility aria-hidden />Wheelchair</li>
      </ul>
      <p className="seat-help">Use arrow keys to move and Space to select.</p>
    </> : <div className="seat-list">
      <div className="seat-selects">
        <label>Section<select value={visible[0].sectionName} onChange={e => { setSection(e.target.value); setRow('') }}>
          {sections.map(group => <option key={group[0].id} value={group[0].sectionName}>
            {group[0].sectionName} · {prices(group)}
          </option>)}
        </select></label>
        <label>Row<select value={list[0].rowLabel} onChange={e => setRow(e.target.value)}>
          {rows.map(line => <option key={line[0].id} value={line[0].rowLabel}>Row {line[0].rowLabel}</option>)}
        </select></label>
      </div>
      {renderRow(list)}
    </div>}
  </>
}
