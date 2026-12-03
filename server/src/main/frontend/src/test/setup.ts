import '@testing-library/jest-dom/vitest'
import { cleanup, configure } from '@testing-library/react'
import { afterEach } from 'vitest'

// CI machines are small and shared: let findBy... and waitFor wait up to 10 s (default 1 s) before failing, so a
// slow machine never fails a test that is right.
configure({ asyncUtilTimeout: 10000 })

afterEach(() => {
  cleanup()
  // Forget cookies between tests.
  for (const cookie of document.cookie.split('; ')) {
    const name = cookie.split('=')[0]
    if (name) {
      document.cookie = `${name}=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/`
    }
  }
})
