import { fireEvent, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { useState } from 'react'
import { describe, expect, it } from 'vitest'
import { useConfirm } from '../lib/useConfirm.tsx'

function Page() {
  const { ask, dialog } = useConfirm()
  const [answer, setAnswer] = useState('none')
  return (
    <>
      <button
        type="button"
        onClick={() =>
          void ask({ title: 'Stop it?', text: 'It stops at once.', yes: 'Stop', danger: true }).then((yes) =>
            setAnswer(yes ? 'yes' : 'no'),
          )
        }
      >
        Open
      </button>
      <output>{answer}</output>
      {dialog}
    </>
  )
}

describe('useConfirm', () => {
  it('puts the focus on the safe button, so Enter changes nothing, and gives the focus back', async () => {
    const user = userEvent.setup()
    render(<Page />)
    await user.click(screen.getByRole('button', { name: 'Open' }))

    expect(screen.getByRole('dialog', { name: 'Stop it?' })).toHaveAccessibleDescription('It stops at once.')
    expect(screen.getByRole('button', { name: 'Cancel' })).toHaveFocus()
    await user.keyboard('{Enter}')

    expect(await screen.findByText('no')).toBeInTheDocument()
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Open' })).toHaveFocus()
  })

  it('Escape means no', async () => {
    const user = userEvent.setup()
    render(<Page />)
    await user.click(screen.getByRole('button', { name: 'Open' }))

    // jsdom does not turn Escape into the dialog's own "cancel" event; browsers do.
    fireEvent(screen.getByRole('dialog'), new Event('cancel', { cancelable: true }))

    expect(await screen.findByText('no')).toBeInTheDocument()
  })

  it('only the named button means yes', async () => {
    const user = userEvent.setup()
    render(<Page />)
    await user.click(screen.getByRole('button', { name: 'Open' }))
    await user.click(screen.getByRole('button', { name: 'Stop' }))

    expect(await screen.findByText('yes')).toBeInTheDocument()
  })
})
