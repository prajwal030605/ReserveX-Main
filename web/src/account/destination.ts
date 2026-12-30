import { workspaces } from './api'

const allowed = new Set(['/', '/account', '/organizer', '/organizer/venues', '/organizer/events/new',
  '/admin', '/admin/events', '/admin/users', '/admin/shows', '/admin/bookings', '/admin/payments',
  '/admin/health', '/admin/audit', ...workspaces.map(role => '/account?workspace=' + role)])
const id = '[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}'
const staffPage = new RegExp('^(?:/organizer/events/' + id + '(?:/shows(?:[?]edit=' + id + ')?)?|/admin/(?:events|bookings)/' + id + ')$')

const reservationPage = new RegExp('^(?:/shows/' + id + '/seats|/checkout/' + id + '(?:/pay)?'
  + '|/bookings(?:/' + id + '(?:/confirmed|/tickets)?)?|/organizer/shows/' + id + '/(?:scan|analytics|attendees))$')

export function destination(value: string | null) {
  return value && (allowed.has(value) || staffPage.test(value) || reservationPage.test(value)) ? value : '/account'
}

export function authLink(page: 'login' | 'register', next: string) {
  return '/' + page + (next === '/account' ? '' : '?next=' + encodeURIComponent(next))
}
