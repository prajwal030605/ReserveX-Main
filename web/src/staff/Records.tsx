import { useState, type FormEvent, type ReactNode } from 'react'
import { ArrowRight, CircleCheck, RefreshCw, Search } from 'lucide-react'
import type { Page } from './api'
import { Empty, Resource, Title } from './Workspace'

export const human = (code: string) => code.charAt(0) + code.slice(1).toLowerCase().replaceAll('_', ' ')
export const short = (value: string) => '…' + value.slice(-8)

export function Badge({ status }: { status: string }) {
  return <span className={'state ' + status}>{human(status)}</span>
}

export function StatusFilter({ options, initial = '' }: { options: string[], initial?: string }) {
  return <label>Status<select name="status" defaultValue={initial}>
    <option value="">All statuses</option>
    {options.map(status => <option key={status} value={status}>
      {status === 'REVIEW' ? 'Needs review' : human(status)}
    </option>)}
  </select></label>
}

type Filters = {
  title: string, path: string, empty: string, children: ReactNode, initial?: string,
  description?: ReactNode, exportAction?: (query: string) => ReactNode,
}

// Keep private lookup values in this component. Pagination and export use the last submitted filters.
export function Records<T extends { id: string }>({ title, path, empty, initial = '', children, description,
  row, exportAction }: Filters & { row: (item: T, done: (message: string) => void) => ReactNode }) {
  const [query, setQuery] = useState(initial)
  const [cursor, setCursor] = useState('')
  const [message, setMessage] = useState('')
  const [revision, setRevision] = useState(0)
  const [dirty, setDirty] = useState(false)
  const params = new URLSearchParams(query)
  if (cursor) params.set('cursor', cursor)

  function refresh(message = '') {
    setMessage(message)
    setRevision(n => n + 1)
  }

  function search(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const filters = new URLSearchParams()
    new FormData(event.currentTarget).forEach((value, key) => {
      const text = String(value).trim()
      if (text) filters.set(key, text)
    })
    setQuery(filters.toString())
    setCursor('')
    setDirty(false)
    refresh()
  }

  return <>
    <Title title={title}>
      <button type="button" className="ghost" onClick={() => refresh()}><RefreshCw aria-hidden /> Refresh</button>
    </Title>
    {description && <div className="ops-intro">{description}</div>}
    <form className="panel ops-filters" onSubmit={search} autoComplete="off" onChange={() => setDirty(true)}>
      {children}
      <button className="action"><Search aria-hidden /> Search</button>
      <button type="button" className="ghost" onClick={e => {
        const form = e.currentTarget.form!
        form.querySelectorAll<HTMLInputElement | HTMLSelectElement>('input, select').forEach(field => { field.value = '' })
        form.requestSubmit()
      }}>Clear</button>
    </form>
    {dirty && <p className="ops-hint">Search to apply your changes.</p>}
    {message && <p role="status" className="saved"><CircleCheck aria-hidden />{message}</p>}
    <Resource<Page<T>> key={revision} path={path + (params.size ? '?' + params : '')}>{({ items, nextCursor }) => <>
      {exportAction && !dirty && items.length > 0 && exportAction(query)}
      {items.length ? <ul className="ops-list" aria-label={title}>
        {items.map(item => <li key={item.id}>{row(item, refresh)}</li>)}
      </ul> : <Empty title="No matching records">{empty}</Empty>}
      {(cursor || nextCursor) && <div className="tools">
        {cursor && <button className="nav-link" onClick={() => setCursor('')}>First page</button>}
        {nextCursor && <button className="nav-link" onClick={() => setCursor(nextCursor)}>Next page <ArrowRight aria-hidden /></button>}
      </div>}
    </>}</Resource>
  </>
}
