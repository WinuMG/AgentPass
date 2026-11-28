// Counting down to the end of an approval request.
//
// The server says how many seconds are left when it answers; the page counts down from that moment with the
// phone's own steady clock. Only time differences are used, so a phone whose clock is wrong still shows the right
// time left.
import { useEffect, useState } from 'react'

/** Seconds left now, given `secondsLeft` measured at `receivedAt` (Date.now() when the answer came). */
export function secondsLeftNow(secondsLeft: number, receivedAt: number, now: number = Date.now()): number {
  // The last tick may be older than the answer: time never runs backwards here.
  const elapsed = Math.max(0, now - receivedAt)
  return Math.max(0, secondsLeft - Math.floor(elapsed / 1000))
}

/** "1:05 left", "0:09 left". */
export function formatLeft(seconds: number): string {
  const minutes = Math.floor(seconds / 60)
  return `${minutes}:${String(seconds % 60).padStart(2, '0')} left`
}

/** A clock that ticks once a second while `running`; returns Date.now() at the last tick. */
export function useTick(running: boolean): number {
  const [now, setNow] = useState(() => Date.now())
  useEffect(() => {
    if (!running) {
      return undefined
    }
    const timer = window.setInterval(() => setNow(Date.now()), 1000)
    return () => window.clearInterval(timer)
  }, [running])
  return now
}
