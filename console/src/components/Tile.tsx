import type { ReactNode } from 'react'
import { Link } from 'react-router'
import type { Load } from '../lib/useLoad.ts'

interface TileProps {
  icon: ReactNode
  title: string
  text: string
  to: string
  load: Load<number>
  /** How it looks when the number is not zero. */
  tone?: 'warn' | 'error'
}

/** One number, and the way to the list behind it. */
export function Tile({ icon, title, text, to, load, tone }: TileProps) {
  if (load.error !== null) {
    return (
      <li className="tile failed">
        <p>
          <strong>{title}</strong>
        </p>
        <p role="alert">{load.error}</p>
        <button type="button" className="button" aria-label={`Try again: ${title}`} onClick={load.retry}>
          Try again
        </button>
      </li>
    )
  }
  const attention = tone !== undefined && load.result !== null && load.result > 0 ? ` ${tone}` : ''
  return (
    <li className={`tile${attention}`}>
      <Link to={to}>
        <span className="tile-top">
          <span className="tile-icon">{icon}</span>
          {title}
        </span>
        <span className="tile-number">
          {load.result === null ? <span className="skeleton" /> : load.result.toLocaleString()}
        </span>
        <span className="tile-text">{text}</span>
      </Link>
    </li>
  )
}
