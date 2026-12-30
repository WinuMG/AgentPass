// The audit log's From and To are the admin's own time, as a datetime-local field writes it: "2026-12-30T18:05".
const pad = (value: number) => String(value).padStart(2, '0')

/** That moment as a datetime-local value, down to the minute. */
export function toLocalMinute(date: Date): string {
  const day = `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
  return `${day}T${pad(date.getHours())}:${pad(date.getMinutes())}`
}

/** That long ago, at the next full minute: never longer ago than asked for. */
export const minutesAgo = (minutes: number) => new Date(Math.ceil(Date.now() / 60_000 - minutes) * 60_000)
