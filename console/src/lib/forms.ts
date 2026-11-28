// Shared by the app and agent forms: redirect URI lines, and server errors shown next to the right field.
import { ApiError, messageOf } from '../api/client.ts'

export type FieldErrors<F extends string> = Partial<Record<F, string[]>>

/** The non-empty lines, trimmed, and the textarea line number each came from (for "Line 3: …"). */
export function redirectLines(text: string): { values: string[]; lines: number[] } {
  const values: string[] = []
  const lines: number[] = []
  text.split(/\r?\n/).forEach((line, index) => {
    const value = line.trim()
    if (value) {
      values.push(value)
      lines.push(index + 1)
    }
  })
  return { values, lines }
}

/** "redirectUris[2]": the error of one line of a one-per-line field. */
const LINE_ERROR = /^(\w+)\[(\d+)]$/

/**
 * Turns a refusal into messages next to fields; anything else becomes the one form message.
 *
 * @param fields  the form's fields, in the order they appear
 * @param lines   for each one-per-line field, the textarea line each sent value came from (a plain array means
 *                redirectUris)
 * @param byCode  problem codes that belong to one field, e.g. { client_exists: 'id' }
 */
export function problemToFields<F extends string>(
  error: unknown,
  fields: readonly F[],
  lines: number[] | Partial<Record<F, number[]>>,
  byCode: Partial<Record<string, F>> = {},
): { fields: FieldErrors<F>; message: string | null } {
  if (!(error instanceof ApiError)) {
    return { fields: {}, message: messageOf(error) }
  }
  const codeField = error.code === undefined ? undefined : byCode[error.code]
  if (codeField !== undefined) {
    return { fields: { [codeField]: [error.message] } as FieldErrors<F>, message: null }
  }
  const found: FieldErrors<F> = {}
  const unknown: string[] = []
  const add = (field: F, text: string) => {
    found[field] = [...(found[field] ?? []), text]
  }
  for (const [key, text] of Object.entries(error.problem.errors ?? {})) {
    const line = LINE_ERROR.exec(key)
    const lineField = line?.[1] as F | undefined
    if (line && lineField !== undefined && (fields as readonly string[]).includes(lineField)) {
      const numbers = Array.isArray(lines) ? (lineField === 'redirectUris' ? lines : []) : (lines[lineField] ?? [])
      const index = Number(line[2])
      add(lineField, `Line ${numbers[index] ?? index + 1}: ${text}`)
    } else if ((fields as readonly string[]).includes(key)) {
      add(key as F, text)
    } else {
      unknown.push(text)
    }
  }
  if (Object.keys(found).length === 0) {
    return { fields: found, message: unknown.length > 0 ? unknown.join(' ') : error.message }
  }
  return { fields: found, message: unknown.length > 0 ? unknown.join(' ') : 'Some fields need a change.' }
}
