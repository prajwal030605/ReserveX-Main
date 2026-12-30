import { useCallback, useEffect, useState } from 'react'
import { code } from './api'

// Preserve the last view through a network outage, but lock actions until a fresh read succeeds.
export function useSnapshot<T>(id: string, load: (id: string) => Promise<T>) {
  const [data, setData] = useState<T>()
  const [error, setError] = useState('')
  const [slow, setSlow] = useState(false)
  const [loading, setLoading] = useState(true)
  const [attempt, setAttempt] = useState(0)
  const refresh = useCallback(() => {
    setLoading(true)
    setSlow(false)
    setAttempt(n => n + 1)
  }, [])

  useEffect(() => {
    let current = true
    const timer = setTimeout(() => setSlow(true), 1500)
    function offline() {
      current = false
      clearTimeout(timer)
      setError('OFFLINE')
      setLoading(false)
    }
    function revisit() {
      if (document.visibilityState === 'visible') refresh()
    }
    if (!navigator.onLine) offline()
    else load(id).then(result => {
      if (!current) return
      setData(result)
      setError('')
    }, failure => {
      if (!current) return
      const reason = code(failure)
      if (['SIGN_IN_REQUIRED', 'HOLD_NOT_FOUND', 'BOOKING_NOT_FOUND', 'ACCOUNT_INACTIVE', 'WORKSPACE_FORBIDDEN'].includes(reason)) {
        setData(undefined)
      }
      setError(reason)
    }).finally(() => {
      clearTimeout(timer)
      if (current) setLoading(false)
    })
    document.addEventListener('visibilitychange', revisit)
    window.addEventListener('online', refresh)
    window.addEventListener('offline', offline)
    return () => {
      current = false
      clearTimeout(timer)
      document.removeEventListener('visibilitychange', revisit)
      window.removeEventListener('online', refresh)
      window.removeEventListener('offline', offline)
    }
  }, [id, load, attempt, refresh])
  return { data, error, refresh, loading, slow }
}
