import { request, refreshToken } from '../account/api'

export type Page<T> = { items: T[], nextCursor: string | null }
export type State = 'DRAFT' | 'REVIEW' | 'REJECTED' | 'APPROVED' | 'ARCHIVED'
export type VenueItem = { id: string, name: string, city: string }
export type Position = {
  rowLabel: string, seatNo: number, x: number, y: number, segment: number, accessible: boolean
}
export type Venue = VenueItem & {
  address: string, timezone: string,
  sections: { id: string, name: string, seats: (Position & { id: string, label: string })[] }[]
}
export type Offer = {
  id: string, seatId: string, label: string, sectionId: string, sectionName: string,
  pricePaise: number, blocked: boolean
}
export type Show = {
  id: string, venueId: string, venueName: string, city: string, timezone: string,
  status: string, startsAt: string, endsAt: string, salesOpenAt: string, salesCloseAt: string, seats: Offer[]
}
export type EventItem = {
  id: string, title: string, category: string, status: State, showCount: number,
  nextShow: string | null, timezone: string | null
}
export type Listing = Pick<EventItem, 'id' | 'title' | 'category' | 'status'> & {
  slug: string, description: string, reviewNote: string | null, shows: Show[], version: number
}
export type Pending = Pick<EventItem, 'id' | 'title' | 'category' | 'showCount'> & { organizer: string }
export type Preview = {
  event: Listing, organizer: string, ownEvent: boolean, organizerActive: boolean, conflictShowIds: string[]
}

export const eventsPath = '/organizer/events'
export const venuesPath = '/organizer/venues'
export const reviewsPath = '/admin/events'

export async function read<T>(path: string): Promise<T> {
  const response = await request(path)
  return response.json()
}

export async function write<T>(path: string, body: object, method: 'POST' | 'PATCH' = 'POST'): Promise<T> {
  const token = await refreshToken()
  const response = await request(path, {
    method, body: JSON.stringify(body),
    headers: { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': token },
  })
  return response.json()
}

export function when(utc: string, zone: string, options: Intl.DateTimeFormatOptions = { dateStyle: 'medium', timeStyle: 'short' }) {
  return new Intl.DateTimeFormat('en-IN', { ...options, timeZone: zone }).format(new Date(utc))
}

export function price(paise: number) {
  return '₹' + (paise / 100).toLocaleString('en-IN', { minimumFractionDigits: paise % 100 ? 2 : 0 })
}

export const categories = {
  CONCERT: 'Concert', COMEDY: 'Comedy', SPORTS: 'Sports', COLLEGE_FEST: 'College fest',
  WORKSHOP: 'Workshop', THEATRE: 'Theatre',
} as const

export function category(value: string) {
  return categories[value as keyof typeof categories] ?? value
}
