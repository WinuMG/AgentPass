/** Leaves the console for a page of AgentPass itself. Its own module, so tests can watch it. */
export function leaveFor(url: string): void {
  window.location.assign(url)
}
