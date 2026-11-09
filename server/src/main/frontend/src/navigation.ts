/** Leaves the React app: a full page load of a server URL (/authorize) or the app's redirect_uri. */
export function goToServerPage(url: string): void {
  window.location.assign(url)
}
