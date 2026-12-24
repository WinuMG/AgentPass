import { screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { renderApp } from '../test/helpers.tsx'

describe('OAuthErrorPage', () => {
  it('explains an unregistered return address', () => {
    renderApp('/oauth/error?reason=INVALID_REDIRECT_URI')

    expect(screen.getByRole('alert')).toHaveTextContent('an address it has not registered')
  })

  it('explains an unknown app', () => {
    renderApp('/oauth/error?reason=UNKNOWN_CLIENT')

    expect(screen.getByRole('alert')).toHaveTextContent('not registered with AgentPass')
  })

  it('says when AgentPass itself has a problem', () => {
    renderApp('/oauth/error?reason=UNAVAILABLE')

    expect(screen.getByRole('alert')).toHaveTextContent('not available for a moment')
  })

  it('never shows text from the URL', () => {
    renderApp('/oauth/error?reason=Call%20+1-555-SCAM%20for%20help')

    expect(screen.getByRole('alert')).toHaveTextContent('This sign-in request is not valid.')
    expect(screen.getByRole('main')).not.toHaveTextContent(/SCAM/)
  })

  it('does not treat built-in object names as reasons', () => {
    renderApp('/oauth/error?reason=toString')

    expect(screen.getByRole('alert')).toHaveTextContent('This sign-in request is not valid.')
  })
})
