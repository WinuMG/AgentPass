import { screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { renderApp } from '../test/helpers.tsx'

describe('NotFoundPage', () => {
  it('says so at an address that does not exist, and leads back to the account', () => {
    renderApp('/no-such-page')

    expect(screen.getByRole('heading', { name: 'This page is not available' })).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Go to your account' })).toHaveAttribute('href', '/account')
    expect(screen.getByTestId('location')).toHaveTextContent(/^\/no-such-page$/)
  })
})
