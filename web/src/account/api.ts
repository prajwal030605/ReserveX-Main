export const workspaces = ['CUSTOMER', 'ORGANIZER', 'ADMIN'] as const
export type Workspace = typeof workspaces[number]
export type Profile = { id: string, displayName: string, email: string, roles: Workspace[] }
type Credentials = { email: string, password: string }

export class AccountError extends Error {
  constructor(public readonly code: string, message: string, public readonly conflictingSeatIds: string[] = [],
    public readonly retryAfter = 0) {
    super(message)
  }
}

export const demoAddress = 'Use a fictional address ending in @example.test for this demo.'

const messages: Record<string, string> = {
  BAD_CREDENTIALS: 'Email or password is incorrect. Please try again.',
  EMAIL_IN_USE: 'That email is already registered. Sign in instead.',
  INVALID_INPUT: 'Check your email, name and password.',
  RESERVED_EMAIL: 'That address is reserved for local demos. Choose a different email.',
  DEMO_EMAIL_REQUIRED: demoAddress,
  LOGIN_LIMIT: 'Too many sign-in attempts. Wait a minute and try again.',
  INVALID_CSRF: 'Your session changed. Please try again.',
  WORKSPACE_FORBIDDEN: 'Your account does not have access to this workspace.',
  ACCOUNT_INACTIVE: 'This account is no longer active. You have been signed out.',
}

export async function request(path: string, options: RequestInit = {}) {
  const response = await fetch('/api/v1' + path, {
    cache: 'no-store', signal: AbortSignal.timeout(12_000), ...options,
  })
  if (!response.ok) {
    const body = await response.json().catch(() => null)
    const code = typeof body?.code === 'string' ? body.code : 'UNAVAILABLE'
    const staff = path.startsWith('/organizer/') || path.startsWith('/admin/')
    const details = staff && typeof body?.detail === 'string' ? body.detail : messages[code]
    const seats = Array.isArray(body?.conflictingSeatIds) ? body.conflictingSeatIds : []
    const seconds = Number(response.headers.get('Retry-After'))
    throw new AccountError(code, details ?? 'Service unavailable. Try again shortly.', seats,
      Number.isSafeInteger(seconds) && seconds > 0 ? seconds : 0)
  }
  return response
}

export function explain(error: unknown) {
  return error instanceof AccountError ? error.message : 'Check your connection and try again.'
}

// Tokens live only in memory. Always request a fresh one after authentication changes.
let csrf: string | undefined
export async function refreshToken() {
  const response = await request('/auth/csrf')
  const body = await response.json()
  if (typeof body?.token !== 'string' || !body.token) throw new Error('Missing token')
  csrf = body.token
  return body.token
}

async function submit(action: 'login' | 'register' | 'logout', body: object) {
  const token = csrf ?? await refreshToken()
  csrf = undefined
  await request('/auth/' + action, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': token },
    body: JSON.stringify(body),
  })
  if (action !== 'register') {
    // A successful write stays successful if this follow-up read fails.
    await refreshToken().catch(() => undefined)
  }
}

export const login = (input: Credentials) => submit('login', input)
export const register = (input: Credentials & { displayName: string }) => submit('register', input)
export const logout = () => submit('logout', {})

export async function getProfile(workspace: string | null): Promise<Profile> {
  const suffix = workspace === null ? '' : '?workspace=' + encodeURIComponent(workspace)
  const response = await request('/me' + suffix)
  const profile = await response.json()
  if (typeof profile?.id !== 'string' || typeof profile.email !== 'string'
      || typeof profile.displayName !== 'string' || !Array.isArray(profile.roles)
      || !profile.roles.length || !profile.roles.every((role: Workspace) => workspaces.includes(role))) {
    throw new Error('Invalid profile')
  }
  return profile
}
