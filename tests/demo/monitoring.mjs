// Run against the disposable demo only. Read the password from a protected file.
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { setTimeout as pause } from 'node:timers/promises'

const password = readFileSync(process.argv[2], 'utf8').trim()
const authorization = 'Basic ' + Buffer.from('admin:' + password).toString('base64')
const base = 'http://127.0.0.1:3300/api/'
const dashboard = 'dashboards/uid/reservex-local'

function request(path, authenticated = true) {
  return fetch(base + path, {
    headers: authenticated ? { authorization } : {},
    redirect: 'error',
    signal: AbortSignal.timeout(5000),
  })
}

async function query(expression) {
  const response = await request('datasources/proxy/uid/reservex-prometheus/api/v1/query?query=' +
    encodeURIComponent(expression))
  assert.equal(response.status, 200, 'Prometheus rejected a dashboard query')
  const body = await response.json()
  assert.equal(body.status, 'success')
  return body.data.result
}

async function verify() {
  assert.equal((await request(dashboard, false)).status, 401, 'Dashboard must require a login')
  const response = await request(dashboard)
  assert.equal(response.status, 200, 'Dashboard unavailable')
  const panels = (await response.json()).dashboard.panels
  assert.equal(panels.length, 10)
  const scrape = await query('up{job="reservex"}')
  assert.equal(scrape.length, 1)
  assert.equal(scrape[0].value[1], '1', 'Metrics listener is down')
  const targets = panels.flatMap(panel => panel.targets)
  assert.equal(targets.length, 16)
  // Histograms can be empty before anyone uses the seat map.
  for (const target of targets) await query(target.expr)
  console.log('Grafana authentication, live scrape and all 16 dashboard queries passed.')
}

// Provisioning and the first scrape can finish after Grafana reports healthy.
for (let retry = 0; ; retry++) {
  try {
    await verify()
    break
  } catch (error) {
    if (retry >= 10) throw error
    await pause(1500)
  }
}
