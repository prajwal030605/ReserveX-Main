export type Readiness = 'ready' | 'database' | 'unreachable' | 'timeout' | 'invalid'

export async function checkReadiness(signal: AbortSignal): Promise<Readiness> {
  const deadline = AbortSignal.timeout(10_000)
  try {
    const response = await fetch('/api/v1/health', {
      headers: { Accept: 'application/json, application/problem+json' },
      cache: 'no-store',
      signal: AbortSignal.any([signal, deadline]),
    })

    // The local proxy can return an empty error response when Spring Boot is down.
    if (response.status !== 200 && response.status !== 503) return 'unreachable'

    const body: unknown = await response.json()
    if (!body || typeof body !== 'object') return 'invalid'
    if (response.status === 503 && 'code' in body && body.code === 'DATABASE_UNAVAILABLE') {
      return 'database'
    }
    if (response.status === 200 && 'status' in body && body.status === 'UP'
        && 'database' in body && body.database === 'UP') {
      return 'ready'
    }
    return 'invalid'
  } catch (error) {
    if (deadline.aborted) return 'timeout'
    return error instanceof SyntaxError ? 'invalid' : 'unreachable'
  }
}
