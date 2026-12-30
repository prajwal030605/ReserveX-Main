import http from 'k6/http'
import exec from 'k6/execution'
import { sleep } from 'k6'
import { Counter, Rate, Trend } from 'k6/metrics'

// All three requests are public. Never follow a redirect or accept a host from the CLI.
const base = 'http://127.0.0.1:8081/api/v1'
const smoke = __ENV.MODE === 'smoke'
const ramp = smoke ? 2 : 30
const steady = smoke ? 6 : 120
const users = smoke ? 3 : 50
const uuid = /^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$/
const event = __ENV.EVENT
const show = __ENV.SHOW
if (!smoke && __ENV.MODE !== 'baseline') throw new Error('Choose smoke or baseline')
if (!uuid.test(event) || !uuid.test(show)) throw new Error('Missing isolated fixture IDs')

export const options = {
  scenarios: {
    browse: {
      executor: 'ramping-vus', startVUs: 0,
      stages: [{ duration: ramp + 's', target: users }, { duration: steady + 's', target: users }],
      gracefulStop: '6s',
    },
  },
  maxRedirects: 0,
  systemTags: ['name', 'status', 'scenario', 'method'],
  summaryTrendStats: ['count', 'min', 'med', 'p(95)', 'p(99)', 'max'],
  thresholds: {
    listing_ms: ['p(95)<500'],
    unexpected: [{ threshold: 'rate<0.01', abortOnFail: true, delayAbortEval: '10s' }],
  },
}

const cold = new Trend('cold_ms', true)
const warm = new Trend('warm_ms', true)
const rampUp = new Trend('ramp_ms', true)
const total = new Trend('steady_ms', true)
const unexpected = new Rate('unexpected')
const errors = new Counter('errors')
const serverErrors = new Counter('server_errors')
const conflicts = new Counter('conflicts')
const plateauUsers = new Trend('plateau_users')
const starts = new Trend('start_seconds')
const routes = [
  {
    name: 'listing', path: '/events?city=Delhi', latency: new Trend('listing_ms', true),
    valid: body => body.items.length === 5 && body.items[0].id === event
      && body.items[0].nextShow.id === show && body.items[0].nextShow.remaining === 59,
  },
  {
    name: 'detail', path: '/events/' + event, latency: new Trend('detail_ms', true),
    valid: body => body.id === event && body.shows.length === 2 && body.shows[0].id === show,
  },
  {
    name: 'seats', path: '/shows/' + show + '/seats', latency: new Trend('seats_ms', true),
    valid: body => body.showId === show && body.seats.length === 60
      && body.seats.some(s => s.label === 'A5' && s.state === 'AVAILABLE'),
  },
]

function request(route, probe) {
  const response = http.get(base + route.path, { timeout: '4s', tags: { name: route.name } })
  let valid = false
  try {
    valid = response.status === 200 && route.valid(response.json())
  } catch (_) {
    // A malformed 200 is an unexpected response too.
  }
  if (probe) {
    if (!valid) throw new Error('Invalid local fixture or failed listing probe')
  } else {
    unexpected.add(!valid)
    errors.add(valid ? 0 : 1)
    serverErrors.add(response.status >= 500 && response.status < 600 ? 1 : 0)
    conflicts.add(response.status === 409 ? 1 : 0)
  }
  return response.timings.duration
}

export function setup() {
  cold.add(request(routes[0], true))
  for (let n = 0; n < 30; n++) warm.add(request(routes[0], true))
}

export default function () {
  const elapsed = (Date.now() - exec.scenario.startTime) / 1000
  const route = routes[exec.vu.iterationInScenario % routes.length]
  const active = exec.instance.vusActive
  const ms = request(route, false)
  starts.add(elapsed)
  if (elapsed < ramp) {
    rampUp.add(ms)
  } else {
    plateauUsers.add(active)
    route.latency.add(ms)
    total.add(ms)
  }
  sleep(1)
}

export function handleSummary(data) {
  const stats = name => data.metrics[name]?.values ?? {}
  const last = stats('start_seconds').max
  if (!(last >= ramp + steady - 2) || !stats('seats_ms').count) {
    return { stdout: JSON.stringify({ incomplete: true, errors: stats('errors').count }) + '\n' }
  }
  const timing = name => {
    const values = stats(name + '_ms')
    return { requests: values.count, p50_ms: values.med, p95_ms: values['p(95)'],
      p99_ms: values['p(99)'], max_ms: values.max }
  }
  const summary = {
    cold_ms: stats('cold_ms').med, warm: timing('warm'), ramp: timing('ramp'),
    steady: timing('steady'), listing: timing('listing'), detail: timing('detail'), seats: timing('seats'),
    ramp_seconds: ramp, steady_seconds: steady, users: stats('plateau_users').max,
    min_users: stats('plateau_users').min, last_start_s: last,
    steady_rps: stats('steady_ms').count / steady, unexpected_rate: stats('unexpected').rate,
    errors: stats('errors').count, http_5xx: stats('server_errors').count, conflicts: stats('conflicts').count,
  }
  return { stdout: JSON.stringify(summary) + '\n' }
}
