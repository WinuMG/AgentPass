import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { expect, it, vi } from 'vitest'
import { MoreMenu } from './MoreMenu.tsx'

function setup() {
  const rotate = vi.fn<() => void>()
  const remove = vi.fn<() => void>()
  render(
    <>
      <MoreMenu
        of="MediBot"
        items={[
          { label: 'Rotate secret', name: 'Rotate secret of MediBot', onSelect: rotate },
          { label: 'Delete', name: 'Delete MediBot', danger: true, onSelect: remove },
        ]}
      />
      <button type="button">Next</button>
    </>,
  )
  return { user: userEvent.setup(), rotate, remove, button: screen.getByRole('button', { name: 'More for MediBot' }) }
}

it('works with the keyboard alone: open, move, choose', async () => {
  const { user, rotate, remove, button } = setup()

  await user.tab()
  expect(button).toHaveFocus()
  await user.keyboard('{Enter}')
  expect(screen.getByRole('menuitem', { name: 'Rotate secret of MediBot' })).toHaveFocus()
  await user.keyboard('{ArrowDown}')
  expect(screen.getByRole('menuitem', { name: 'Delete MediBot' })).toHaveFocus()
  await user.keyboard('{ArrowDown}{ArrowUp}{Enter}')

  expect(remove).toHaveBeenCalledOnce()
  expect(rotate).not.toHaveBeenCalled()
  expect(screen.queryByRole('menu')).not.toBeInTheDocument()
})

it('closes with Escape and gives the focus back, without doing anything', async () => {
  const { user, rotate, remove, button } = setup()

  await user.click(button)
  await user.keyboard('{Escape}')

  expect(screen.queryByRole('menu')).not.toBeInTheDocument()
  expect(button).toHaveFocus()
  expect(rotate).not.toHaveBeenCalled()
  expect(remove).not.toHaveBeenCalled()
})

it('closes when the person clicks somewhere else', async () => {
  const { user, button } = setup()

  await user.click(button)
  await user.click(screen.getByRole('button', { name: 'Next' }))

  expect(screen.queryByRole('menu')).not.toBeInTheDocument()
})
