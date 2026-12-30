import type { ReactNode } from 'react'

export interface Column<T> {
  title: string
  cell: (row: T) => ReactNode
}

interface DataTableProps<T> {
  /** What is listed, for screen readers. */
  label: string
  /** The first column names the row. At most five, so everything fits next to the buttons. */
  columns: Column<T>[]
  /** null while the first answer is on its way. */
  rows: T[] | null
  rowKey: (row: T) => string | number
  rowClass?: (row: T) => string | undefined
  rowTestId?: (row: T) => string
  /** The row's buttons. */
  actions?: (row: T) => ReactNode
  /** An answer to a new search is on its way: the old rows fade. */
  busy?: boolean
  /** Shown instead of the table when there is no row. */
  empty: ReactNode
}

const PLACEHOLDERS = [1, 2, 3, 4]

/**
 * A list as a table. Where the room is narrow (a phone), CSS turns each row into a card with the column names beside the
 * values, so nothing is cut off and nobody scrolls sideways. The roles are written out because some browsers forget
 * that a table is a table once its display changes.
 */
export function DataTable<T>(props: DataTableProps<T>) {
  const { label, columns, rows, rowKey, rowClass, rowTestId, actions, busy = false, empty } = props
  if (rows !== null && rows.length === 0) {
    return <div aria-busy={busy}>{empty}</div>
  }
  const [name, ...others] = columns
  return (
    <div className="data" aria-busy={busy || rows === null}>
      {rows === null && (
        <output className="visually-hidden">Loading…</output>
      )}
      <table role="table" aria-label={label}>
        <thead role="rowgroup">
          <tr role="row">
            {columns.map((column) => (
              <th key={column.title} scope="col" role="columnheader">
                {column.title}
              </th>
            ))}
            {actions && (
              <th scope="col" role="columnheader">
                <span className="visually-hidden">Actions</span>
              </th>
            )}
          </tr>
        </thead>
        <tbody role="rowgroup">
          {rows === null &&
            PLACEHOLDERS.map((line) => (
              <tr key={line} role="row" aria-hidden="true">
                {columns.map((column) => (
                  <td key={column.title} role="cell">
                    <span className="skeleton" />
                  </td>
                ))}
                {actions && <td role="cell" />}
              </tr>
            ))}
          {rows?.map((row) => (
            <tr key={rowKey(row)} role="row" className={rowClass?.(row)} data-testid={rowTestId?.(row)}>
              <th scope="row" role="rowheader">
                {name!.cell(row)}
              </th>
              {others.map((column) => (
                <td key={column.title} role="cell" data-label={column.title}>
                  {column.cell(row)}
                </td>
              ))}
              {actions && (
                <td role="cell" className="row-actions">
                  {actions(row)}
                </td>
              )}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}
