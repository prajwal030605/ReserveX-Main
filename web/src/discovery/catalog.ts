import { useLocation } from 'react-router'
import { categories, price, when } from '../catalog'

type Event = { id: string, title: string, category: string, slug: string }
export type Show = {
  id: string, venueName: string, address: string, city: string, timezone: string,
  startsAt: string, endsAt: string, salesOpenAt: string, salesCloseAt: string, cancelUntil: string, serverNow: string,
  state: 'ON_SALE' | 'UPCOMING' | 'SOLD_OUT' | 'CLOSED' | 'UNAVAILABLE',
  remaining: number, accessibleRemaining: number, minPaise: number | null, maxPaise: number | null,
}
export type Card = Event & { nextShow: Show, fromPaise: number | null }
export type Results = { items: Card[], nextCursor: string | null }
export type Detail = Event & { description: string, shows: Show[], maxSeats: number, holdSeconds: number }

export function useFilters() {
  const { pathname, search } = useLocation()
  const query = new URLSearchParams(search)
  query.delete('show')
  if (pathname === '/' && !query.has('city')) query.set('city', 'Delhi')
  return query
}

export function eventsUrl(filters: URLSearchParams, changes: Record<string, string> = {}) {
  const next = new URLSearchParams(filters)
  if (Object.keys(changes).length) next.delete('cursor')
  for (const [key, value] of Object.entries(changes)) {
    if (value.trim()) next.set(key, value.trim())
    else next.delete(key)
  }
  return '/events' + (next.size ? '?' + next : '')
}

export function eventUrl(item: Card, filters: URLSearchParams) {
  const next = new URLSearchParams(filters)
  next.set('show', item.nextShow.id)
  return '/events/' + item.id + (next.size ? '?' + next : '')
}

// Only assets from the local approved set. A listing can never supply a remote image URL.
export function artwork(event: Event) {
  if (event.slug === 'rooftop-sessions') return '/events/rooftop.jpg'
  const file = ['CONCERT', 'THEATRE', 'COMEDY', 'WORKSHOP'].includes(event.category)
    ? event.category.toLowerCase() : 'rooftop'
  return '/events/' + file + '.jpg'
}

export function localTime(show: Pick<Show, 'startsAt' | 'timezone'>, utc = show.startsAt) {
  const day = when(utc, show.timezone, { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' })
  const time = when(utc, show.timezone, { hour: 'numeric', minute: '2-digit', hour12: true, timeZoneName: 'short' })
  return day + ', ' + time.replace(/\b(am|pm)\b/i, part => part.toUpperCase())
}

export function availability(show: Show) {
  switch (show.state) {
    case 'UPCOMING': return 'Sales open ' + localTime(show, show.salesOpenAt)
    case 'SOLD_OUT': return 'Sold out'
    case 'CLOSED': return 'Sales closed'
    case 'UNAVAILABLE': return 'Unavailable'
    case 'ON_SALE': return show.remaining + (show.remaining === 1 ? ' seat available' : ' seats available')
  }
}

export function range({ minPaise, maxPaise }: Show) {
  if (minPaise === null || maxPaise === null) return 'No tickets available'
  return price(minPaise) + (minPaise === maxPaise ? '' : ' – ' + price(maxPaise))
}

const positive = (n: unknown) => Number.isSafeInteger(n) && Number(n) > 0
const text = (value: unknown) => typeof value === 'string' && value.trim().length > 0
const validEvent = (e: Event) => text(e.id) && text(e.slug) && text(e.title) && Object.hasOwn(categories, e.category)

function validShow(show: Show) {
  // A failed or incomplete response must not produce an actionable show.
  const times = [show.startsAt, show.endsAt, show.salesOpenAt, show.salesCloseAt, show.serverNow, show.cancelUntil]
  if (!times.every(time => text(time) && Number.isFinite(Date.parse(time)))) return false
  if (![show.id, show.venueName, show.city, show.address, show.timezone].every(text)) return false
  new Intl.DateTimeFormat('en-IN', { timeZone: show.timezone }) // Reject unsupported venue zones.
  return Number.isSafeInteger(show.remaining) && show.remaining >= 0 && Number.isSafeInteger(show.accessibleRemaining)
    && show.accessibleRemaining >= 0 && show.accessibleRemaining <= show.remaining
    && (show.minPaise === null && show.maxPaise === null || positive(show.minPaise) && positive(show.maxPaise))
    && ['ON_SALE', 'UPCOMING', 'SOLD_OUT', 'CLOSED', 'UNAVAILABLE'].includes(show.state)
    && (show.state !== 'ON_SALE' || show.remaining > 0 && show.minPaise !== null)
}

export function validateResults(data: Results) {
  return Array.isArray(data.items) && data.items.every(item =>
    validEvent(item) && validShow(item.nextShow) && (item.fromPaise === null || positive(item.fromPaise)))
    && (data.nextCursor === null || text(data.nextCursor))
}

export function validateDetail(data: Detail) {
  return validEvent(data) && text(data.description) && positive(data.holdSeconds) && positive(data.maxSeats)
    && Array.isArray(data.shows) && data.shows.length > 0 && data.shows.every(validShow)
}
