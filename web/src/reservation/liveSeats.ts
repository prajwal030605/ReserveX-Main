import { useCallback, useEffect, useRef, useState } from 'react'
import { portfolio } from '../portfolio'
import { code, inventory, loadShow, validId } from './api'

type Snapshot = Awaited<ReturnType<typeof loadShow>>
export type LinkState = 'connecting' | 'live' | 'reconnecting' | 'polling' | 'periodic'

// An event identifies a change, never an owner or the current state of a seat.
function notificationId(raw: unknown, show: string): string | undefined {
  if (typeof raw !== 'string' || raw.length > 1024) return
  try {
    const { showId, type, eventId, seatIds } = JSON.parse(raw)
    if (showId !== show || typeof eventId !== 'string' || !validId(eventId) || !Array.isArray(seatIds)) return
    if (type === 'SHOW_CANCELLED' && seatIds.length === 0) return eventId
    if (type === 'SEATS_CHANGED' && seatIds.length > 0 && seatIds.length <= 6
      && seatIds.every(id => typeof id === 'string' && validId(id))) return eventId
  } catch { /* Ignore malformed messages. The safety read still runs. */ }
}

export function useLiveSeats(id: string) {
  const [data, setData] = useState<Snapshot>()
  const [link, setLink] = useState<LinkState>('connecting')
  const [error, setError] = useState('')
  const [loading, setLoading] = useState(true)
  const [slow, setSlow] = useState(false)
  const reload = useRef(() => {})
  const refresh = useCallback(() => reload.current(), [])

  useEffect(() => {
    let socket: WebSocket | undefined
    let handshake: number, retry: number, poll: number, slowTimer: number
    let batch: number | undefined
    let generation = 0
    let pendingReads = 0
    let mustFinish = false
    let catchUp = false
    let failures = 0
    let snapshot: Snapshot | undefined
    const recent = new Set<string>()
    const visible = () => navigator.onLine && document.visibilityState === 'visible'

    // Refresh the session and active holds on explicit reads and reconnects.
    // Routine pushes and polling need only the public map.
    async function read(full: boolean) {
      if (!navigator.onLine) return
      const version = ++generation
      pendingReads++
      catchUp = false
      clearTimeout(batch)
      batch = undefined
      clearTimeout(poll)
      clearTimeout(slowTimer)
      if (full) snapshot = undefined
      if (!snapshot) {
        setLoading(true)
        setSlow(false)
        slowTimer = window.setTimeout(() => setSlow(true), 1500)
      }
      let healthy = false
      try {
        const next = snapshot?.plan ? { ...snapshot, plan: await inventory(id) } : await loadShow(id)
        if (version !== generation) return
        snapshot = next
        setData(next)
        setError('')
        healthy = !!socket && socket.readyState === WebSocket.OPEN
        // An upgrade that drops before the snapshot arrives is still a failed reconnect.
        if (healthy) failures = 0
        setLink(portfolio ? 'periodic' : healthy ? 'live' : failures ? 'polling' : 'connecting')
      } catch (failure) {
        if (version !== generation) return
        const reason = code(failure)
        setError(reason)
        if (reason === 'SHOW_NOT_FOUND' || reason === 'ACCOUNT_INACTIVE') {
          pause()
          return
        }
      } finally {
        pendingReads--
        if (version === generation) {
          mustFinish = false
          clearTimeout(slowTimer)
          setLoading(false)
          // A healthy socket can still miss an event. Refresh after completion, never on a fixed interval.
          if (visible()) {
            const delay = healthy ? 30_000 : 4500 + Math.random() * 1000
            poll = window.setTimeout(() => read(false), catchUp ? 120 : delay)
          }
        }
      }
    }

    function invalidate(raw: unknown) {
      const event = notificationId(raw, id)
      if (!event || recent.has(event)) return
      recent.add(event)
      if (recent.size > 64) recent.delete(recent.values().next().value!)
      if (batch !== undefined || catchUp) return
      // One newer read may overtake a slow reply. Further messages share a single follow-up
      // so a busy show cannot continuously discard every in-flight response.
      if (mustFinish || pendingReads >= 2) {
        catchUp = true
        return
      }
      mustFinish = pendingReads > 0
      // Retire a pre-change HTTP response immediately, even during the coalescing window.
      generation++
      clearTimeout(poll)
      batch = window.setTimeout(() => read(false), 120)
    }

    function closeSocket() {
      clearTimeout(handshake)
      const old = socket
      socket = undefined
      old?.close()
    }

    function disconnected() {
      closeSocket()
      if (!visible()) return
      failures++
      // Repeated failed upgrades must not interrupt a fallback read or postpone the next poll.
      if (failures === 1) {
        setLink('reconnecting')
        read(true)
      }
      retry = window.setTimeout(connect, Math.min(30, 2 ** (failures - 1)) * 1000)
    }

    function connect() {
      if (!visible()) return
      const protocol = location.protocol === 'https:' ? 'wss:' : 'ws:'
      let next: WebSocket
      try { next = new WebSocket(protocol + '//' + location.host + '/ws/seats?showId=' + id) }
      catch { disconnected(); return }
      socket = next
      handshake = window.setTimeout(disconnected, 6000)
      next.onopen = () => {
        if (socket !== next) return
        clearTimeout(handshake)
        if (failures) setLink('reconnecting')
        read(true)
      }
      next.onmessage = message => { if (socket === next) invalidate(message.data) }
      next.onerror = next.onclose = () => { if (socket === next) disconnected() }
    }

    function pause() {
      generation++
      clearTimeout(retry)
      clearTimeout(poll)
      clearTimeout(batch)
      batch = undefined
      catchUp = false
      mustFinish = false
      clearTimeout(slowTimer)
      closeSocket()
    }

    function start() {
      // The portfolio proxy serves HTTP only. Use the existing visible-tab polling cycle.
      if (portfolio) {
        void read(true)
        return
      }
      // A fast handshake needs one initial read. A slow upgrade must not block the map.
      setLoading(true)
      poll = window.setTimeout(() => read(true), 200)
      connect()
    }

    function resume() {
      pause()
      if (!navigator.onLine) {
        setError('OFFLINE')
        setLoading(false)
      } else if (visible()) {
        failures = 0
        setLink(portfolio ? 'periodic' : 'reconnecting')
        start()
      }
    }

    reload.current = () => read(true)
    if (visible()) start()
    else if (!portfolio && navigator.onLine) read(true)
    else resume()
    document.addEventListener('visibilitychange', resume)
    window.addEventListener('online', resume)
    window.addEventListener('offline', resume)
    return () => {
      pause()
      document.removeEventListener('visibilitychange', resume)
      window.removeEventListener('online', resume)
      window.removeEventListener('offline', resume)
    }
  }, [id])
  return { data, link, error, loading, slow, refresh }
}
