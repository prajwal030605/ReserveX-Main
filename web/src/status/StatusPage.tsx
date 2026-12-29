import { useEffect, useState } from 'react'
import {
  Activity, CircleCheck, CircleHelp, CircleX, Clock3, Database, LoaderCircle,
  Monitor, RefreshCw, Server,
} from 'lucide-react'
import { checkReadiness, type Readiness } from './readiness'
import tickets from './tickets.svg'

type Check = { state: 'checking' | 'slow' } | { state: Readiness, checkedAt: Date }

const results = {
  checking: {
    title: 'Checking services', description: 'Connecting to the API and database…',
    api: 'Checking', database: 'Checking',
  },
  slow: {
    title: 'Still checking', description: 'Waking up the demo server…',
    api: 'Checking', database: 'Checking',
  },
  ready: {
    title: 'All systems ready', description: 'The API and database are connected.',
    api: 'Up', database: 'Up',
  },
  database: {
    title: 'Database unavailable',
    description: 'Check that PostgreSQL is running. Wait five seconds and try again.',
    api: 'Up', database: 'Unavailable',
  },
  unreachable: {
    title: 'API unavailable',
    description: 'Check that Spring Boot is running on port 8080, then try again.',
    api: 'Unavailable', database: 'Unknown',
  },
  timeout: {
    title: 'Check timed out',
    description: 'The API took too long to respond. Check the local services and try again.',
    api: 'Unknown', database: 'Unknown',
  },
  invalid: {
    title: 'Unexpected response',
    description: 'Check that the ReserveX API is running on port 8080, then try again.',
    api: 'Unknown', database: 'Unknown',
  },
} as const

const serviceStates = {
  Up: { Icon: CircleCheck, color: 'text-success' },
  Unavailable: { Icon: CircleX, color: 'text-error' },
  Unknown: { Icon: CircleHelp, color: 'text-secondary' },
  Checking: { Icon: LoaderCircle, color: 'text-primary' },
}

function Service({ name, status, icon: Icon }: {
  name: string
  status: keyof typeof serviceStates
  icon: typeof Server
}) {
  const { Icon: Marker, color } = serviceStates[status]
  return (
    <li className="flex items-center gap-3 py-4">
      <span className="hidden size-10 shrink-0 place-items-center rounded-lg bg-tint text-primary @min-[340px]:grid">
        <Icon size={21} aria-hidden="true" />
      </span>
      <span className="font-semibold">{name}</span>
      <span className={`ml-auto flex items-center gap-2 text-sm font-semibold ${color}`}>
        <Marker size={18} aria-hidden="true" />
        {status === 'Checking'
          ? <span className="h-3 w-14 rounded bg-tint motion-safe:animate-pulse"><span className="sr-only">Checking</span></span>
          : status}
      </span>
    </li>
  )
}

export function StatusPage() {
  const [attempt, setAttempt] = useState(0)
  const [check, setCheck] = useState<Check>({ state: 'checking' })
  const { state } = check
  const pending = state === 'checking' || state === 'slow'
  const { title, description, api, database } = results[state]

  useEffect(() => {
    const controller = new AbortController()
    const timer = window.setTimeout(() => setCheck({ state: 'slow' }), 1500)
    checkReadiness(controller.signal).then(result => {
      window.clearTimeout(timer)
      if (!controller.signal.aborted) setCheck({ state: result, checkedAt: new Date() })
    })
    return () => {
      window.clearTimeout(timer)
      controller.abort()
    }
  }, [attempt])

  function retry() {
    if (pending) return
    setCheck({ state: 'checking' })
    setAttempt(current => current + 1)
  }

  return (
    <>
      <header className="border-b border-line">
        <div className="mx-auto flex h-16 max-w-6xl items-center justify-between px-4 md:h-20 md:px-8">
          <div className="flex items-center gap-2 text-xl font-bold tracking-tight md:text-2xl">
            <img src="/ticket.svg" width="32" height="32" alt="" />
            ReserveX
          </div>
          <span className="flex items-center gap-2 text-sm font-medium text-secondary">
            <Monitor size={18} aria-hidden="true" />
            <span>Local<span className="max-[359px]:hidden"> environment</span></span>
          </span>
        </div>
      </header>
      <main className="mx-auto max-w-[908px] px-4 py-8 md:px-8 md:py-[clamp(3rem,10vh,8rem)]">
        <div className="ticket @container rounded-xl border border-line bg-white">
          <div role="status" aria-atomic="true">
            <div className="flex flex-col-reverse items-center justify-between gap-4 p-5 text-center @2xl:flex-row @2xl:px-10 @2xl:py-8 @2xl:text-left">
              <div>
                <p className="flex items-center justify-center gap-2 text-sm font-bold uppercase tracking-widest text-primary @2xl:justify-start">
                  <Activity size={20} aria-hidden="true" />
                  System status
                </p>
                <h1 className="mt-3 text-[2rem] leading-tight font-bold tracking-[-0.045em] text-balance @2xl:mt-4 @2xl:text-5xl">
                  {title}
                </h1>
                <p className="mt-3 max-w-md text-pretty text-secondary">{description}</p>
              </div>
              <img src={tickets} alt="" width="284" height="204" className="w-32 shrink-0 @2xl:w-[32%]" />
            </div>
            <div className="perforation" />
            <ul className="mx-5 divide-y divide-line py-2 @2xl:mx-10">
              <Service name="Spring Boot API" icon={Server} status={api} />
              <Service name="PostgreSQL" icon={Database} status={database} />
            </ul>
          </div>
          <div className="mx-5 flex flex-col items-center justify-between gap-4 border-t border-line py-5 @xl:flex-row @2xl:mx-10 @2xl:py-6">
            <div className="flex items-center gap-2 text-sm text-secondary tabular-nums">
              <Clock3 size={16} aria-hidden="true" />
              {'checkedAt' in check ? (
                <span>Last checked <time dateTime={check.checkedAt.toISOString()}>
                  {check.checkedAt.toLocaleTimeString('en-IN', { timeZoneName: 'short' })}
                </time></span>
              ) : 'Checking now…'}
            </div>
            <button type="button" onClick={retry} aria-disabled={pending}
              className="flex min-h-12 w-full items-center justify-center gap-2 rounded-lg bg-primary px-6 font-semibold text-white hover:bg-[#2f2a9d] focus-visible:outline-3 focus-visible:outline-offset-4 focus-visible:outline-primary aria-disabled:cursor-wait @xl:w-auto">
              <RefreshCw size={18} aria-hidden="true" className={pending ? 'motion-safe:animate-spin' : ''} />
              {pending ? 'Checking…' : state === 'ready' ? 'Check again' : 'Try again'}
            </button>
          </div>
        </div>
      </main>
    </>
  )
}
