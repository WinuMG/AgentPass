import type { ReactNode } from 'react'
import { AlertCircleIcon, BanIcon, CheckCircleIcon, CrossCircleIcon, PauseIcon } from './icons.tsx'

export type BadgeTone = 'ok' | 'warn' | 'error' | 'blocked' | 'paused' | 'plain'

const ICONS: Record<Exclude<BadgeTone, 'plain'>, ReactNode> = {
  ok: <CheckCircleIcon />,
  warn: <AlertCircleIcon />,
  error: <CrossCircleIcon />,
  blocked: <BanIcon />,
  paused: <PauseIcon />,
}

/** A state in a word, with an icon: never only a colour. */
export function Badge({ tone, children }: { tone: BadgeTone; children: ReactNode }) {
  return (
    <span className={`badge ${tone}`}>
      {tone !== 'plain' && ICONS[tone]}
      {children}
    </span>
  )
}
