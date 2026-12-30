// Keys this app used to store under names from before the rename. Copy each one to its new name, once, so nobody
// sees the tour again or loses the contacts they saved.
const renamed: Record<string, string> = {
  'fbs:welcome-hidden': 'bookaspace:welcome-hidden',
  'fbs:last-organization': 'bookaspace:last-organization',
  'fbs:booking-tour-done': 'bookaspace:booking-tour-done',
  'fbs:picked-a-time': 'bookaspace:picked-a-time',
  'custom-pocs': 'custom-contacts',
}

export default defineNuxtPlugin(() => {
  for (const key of Object.keys(localStorage)) {
    const next = renamed[key] ?? (key.startsWith('fbs:setup-hidden:') ? key.replace('fbs:', 'bookaspace:') : undefined)
    if (!next) continue
    if (localStorage.getItem(next) === null) localStorage.setItem(next, localStorage.getItem(key)!)
    localStorage.removeItem(key)
  }
})
