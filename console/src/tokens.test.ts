/// <reference types="node" />
import { readFileSync } from 'node:fs'
import { expect, it } from 'vitest'

// Vitest runs in console/. The two apps are built apart and cannot import one shared file, so each has a copy.
const read = (path: string) => readFileSync(path, 'utf8').replaceAll('\r\n', '\n')

it('has the same colours, type and spacing as the user pages', () => {
  expect(read('src/tokens.css')).toBe(read('../server/src/main/frontend/src/tokens.css'))
})
