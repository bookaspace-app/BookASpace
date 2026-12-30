// What the browser keeps of whoever is signed in, and when it has to be forgotten: the next person to sign in, in the same tab, must not see it.
import type { QueryClient } from '@tanstack/vue-query'

/** What the slots picked for booking are kept under, for each organization (composables/basket.ts). */
export const BASKET_PREFIX = 'booking-basket:'

/** Whose the picked slots in this tab are. Kept with them, as both outlive a reload. */
const OWNER_KEY = 'bookaspace:basket-owner'

/**
 * Follows who is signed in. Give what it returns the ID of the account each time it may have changed: null when nobody is signed in, and undefined while that
 * isn't known, which it also is for a moment while signing in and out.
 */
export function followAccount(queryClient: () => QueryClient, storage: Storage) {
  let last: string | null | undefined

  return (id: string | null | undefined) => {
    if (id === undefined || id === last) {
      return
    }

    if (last && id) {
      // What is on show is read again, as the other account
      queryClient().resetQueries()
    }
    else if (last) {
      // Nothing is read again, as there is nobody to read it as. Not `clear()`, after which what is on show would keep what it has.
      queryClient().getQueryCache().getAll().forEach(query => query.reset())
    }

    last = id

    // Somebody whose session ran out finds what they picked when they are back. Anybody else doesn't.
    if (id && storage.getItem(OWNER_KEY) !== id) {
      if (storage.getItem(OWNER_KEY)) {
        Object.keys(storage).filter(key => key.startsWith(BASKET_PREFIX)).forEach(key => storage.removeItem(key))
      }
      storage.setItem(OWNER_KEY, id)
    }
  }
}
