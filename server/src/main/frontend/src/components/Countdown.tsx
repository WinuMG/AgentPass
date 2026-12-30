import { formatLeft } from '../lib/countdown.ts'

/** How long a request lives on the server (agentpass.ciba-request-ttl). Only the bar uses it; the number is exact. */
const FULL_SECONDS = 120
/** A screen reader hears the time at these moments, not every second. */
const MOMENTS = [10, 30, 60]

/** The time left, as a number and a bar that gets shorter. */
export function Countdown({ seconds }: { seconds: number }) {
  const moment = MOMENTS.find((mark) => seconds <= mark)
  return (
    <div className={seconds <= 30 ? 'countdown soon' : 'countdown'}>
      <span className="countdown-number">{formatLeft(seconds)}</span>
      <span className="countdown-bar" aria-hidden="true">
        <span style={{ width: `${Math.min(100, (seconds / FULL_SECONDS) * 100)}%` }} />
      </span>
      <output className="visually-hidden">
        {seconds > 0 && moment !== undefined && (moment === 60 ? 'Less than 1 minute left' : `Less than ${moment} seconds left`)}
      </output>
    </div>
  )
}
