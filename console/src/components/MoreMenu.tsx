import { useEffect, useId, useLayoutEffect, useRef, useState, type KeyboardEvent } from 'react'
import { MoreIcon } from './icons.tsx'

export interface MenuItem {
  label: string
  /** The whole name for screen readers, for example "Delete MediBot". */
  name: string
  danger?: boolean
  onSelect: () => void
}

/**
 * The less used actions of one row. Enter or the arrow keys open it, the arrows move, Escape and Tab close it, and the
 * focus goes back to the button. The list is placed on the screen, not in the table, so no edge cuts it off.
 */
export function MoreMenu({ of, items, disabled }: { of: string; items: MenuItem[]; disabled?: boolean }) {
  const id = useId()
  const [open, setOpen] = useState(false)
  const button = useRef<HTMLButtonElement>(null)
  const menu = useRef<HTMLDivElement>(null)

  useLayoutEffect(() => {
    if (!open || !button.current || !menu.current) {
      return
    }
    const from = button.current.getBoundingClientRect()
    const size = menu.current.getBoundingClientRect()
    const below = from.bottom + 4 + size.height <= window.innerHeight
    menu.current.style.top = `${Math.max(8, below ? from.bottom + 4 : from.top - 4 - size.height)}px`
    menu.current.style.left = `${Math.max(8, from.right - size.width)}px`
    choices(menu.current)[0]?.focus()
  }, [open])

  useEffect(() => {
    if (!open) {
      return undefined
    }
    const outside = (event: Event) => {
      const target = event.target as Node
      if (!menu.current?.contains(target) && !button.current?.contains(target)) {
        setOpen(false)
      }
    }
    const away = () => setOpen(false)
    document.addEventListener('pointerdown', outside)
    window.addEventListener('resize', away)
    window.addEventListener('scroll', away, true)
    return () => {
      document.removeEventListener('pointerdown', outside)
      window.removeEventListener('resize', away)
      window.removeEventListener('scroll', away, true)
    }
  }, [open])

  function close() {
    setOpen(false)
    button.current?.focus()
  }

  function onMenuKey(event: KeyboardEvent<HTMLDivElement>) {
    const all = choices(event.currentTarget)
    const now = all.indexOf(document.activeElement as HTMLButtonElement)
    const to = { ArrowDown: now + 1, ArrowUp: now - 1 + all.length, Home: 0, End: all.length - 1 }[event.key]
    if (to !== undefined) {
      event.preventDefault()
      all[to % all.length]?.focus()
    } else if (event.key === 'Escape') {
      event.preventDefault()
      event.stopPropagation()
      close()
    } else if (event.key === 'Tab') {
      close()
    }
  }

  return (
    <span className="more">
      <button
        ref={button}
        type="button"
        className="button icon-only"
        aria-label={`More for ${of}`}
        aria-haspopup="menu"
        aria-expanded={open}
        aria-controls={open ? id : undefined}
        disabled={disabled}
        onClick={() => setOpen(!open)}
        onKeyDown={(event) => {
          if (event.key === 'ArrowDown' && !open) {
            event.preventDefault()
            setOpen(true)
          }
        }}
      >
        <MoreIcon />
      </button>
      {open && (
        <div ref={menu} id={id} role="menu" tabIndex={-1} aria-label={`More for ${of}`} className="menu" onKeyDown={onMenuKey}>
          {items.map((item) => (
            <button
              key={item.label}
              type="button"
              role="menuitem"
              tabIndex={-1}
              className={item.danger ? 'danger' : undefined}
              aria-label={item.name}
              onClick={() => {
                // The focus first: a dialog that opens now gives it back to this button.
                close()
                item.onSelect()
              }}
            >
              {item.label}
            </button>
          ))}
        </div>
      )}
    </span>
  )
}

const choices = (menu: HTMLElement) => [...menu.querySelectorAll<HTMLButtonElement>('[role="menuitem"]')]
