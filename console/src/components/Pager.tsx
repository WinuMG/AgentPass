interface PagerProps {
  /** The first page is 0. */
  page: number
  pageSize: number
  total: number
  onPage: (page: number) => void
  previous?: string
  next?: string
}

/** "Previous, Page 2 of 5, Next" under a table; nothing when everything fits on one page. */
export function Pager({ page, pageSize, total, onPage, previous = 'Previous', next = 'Next' }: PagerProps) {
  const pages = Math.ceil(total / pageSize)
  if (pages <= 1) {
    return null
  }
  return (
    <nav className="pager" aria-label="Pages">
      <button type="button" className="button" disabled={page === 0} onClick={() => onPage(page - 1)}>
        {previous}
      </button>
      <span>
        Page {Math.min(page + 1, pages)} of {pages}
      </span>
      <button type="button" className="button" disabled={page + 1 >= pages} onClick={() => onPage(page + 1)}>
        {next}
      </button>
    </nav>
  )
}
