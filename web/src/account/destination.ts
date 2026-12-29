import { workspaces } from './api'

// Only destinations implemented in M2 can be opened after sign-in.
const allowed = new Set(['/', '/account', ...workspaces.map(role => '/account?workspace=' + role)])

export function destination(value: string | null) {
  return value && allowed.has(value) ? value : '/account'
}

export function authLink(page: 'login' | 'register', next: string) {
  return '/' + page + (next === '/account' ? '' : '?next=' + encodeURIComponent(next))
}
