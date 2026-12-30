import { QueryClient, QueryObserver } from '@tanstack/vue-query'
import { beforeEach, describe, expect, it } from 'vitest'
import { followAccount } from '../lib/account-data'

/** As much of `sessionStorage` as is used, which lists what it has as its own properties. */
function fakeStorage(items: Record<string, string>) {
  const storage = { ...items } as Record<string, unknown>
  const hidden = (value: unknown) => ({ value, enumerable: false })
  return Object.defineProperties(storage, {
    getItem: hidden((key: string) => items[key] ?? null),
    setItem: hidden((key: string, value: string) => {
      storage[key] = items[key] = value
    }),
    removeItem: hidden((key: string) => {
      // eslint-disable-next-line @typescript-eslint/no-dynamic-delete -- what a storage does
      delete storage[key]
      // eslint-disable-next-line @typescript-eslint/no-dynamic-delete -- what a storage does
      delete items[key]
    }),
  }) as unknown as Storage
}

describe('what is kept of an account', () => {
  let client: QueryClient
  const me = () => client.getQueryData(['me'])

  beforeEach(() => {
    client = new QueryClient()
    client.setQueryData(['me'], 'Sam')
  })

  it('is forgotten when they sign out, also by what is on show, and nothing is asked for', () => {
    let asked = 0
    const observer = new QueryObserver(client, { queryKey: ['me'], queryFn: () => ++asked, staleTime: Infinity })
    const stop = observer.subscribe(() => {})
    const follow = followAccount(() => client, fakeStorage({}))
    follow('sam')

    follow(undefined)
    expect(me()).toBe('Sam')
    follow(null)

    expect(me()).toBeUndefined()
    expect(observer.getCurrentResult().data).toBeUndefined()
    expect(asked).toBe(0)
    stop()
  })

  it('is forgotten when somebody else is signed in, and read again if it is on show', async () => {
    const observer = new QueryObserver(client, { queryKey: ['me'], queryFn: async () => 'Alex', staleTime: Infinity })
    const stop = observer.subscribe(() => {})
    const follow = followAccount(() => client, fakeStorage({}))
    follow('sam')

    follow('alex')

    expect(me()).toBeUndefined()
    await expect.poll(me).toBe('Alex')
    stop()
  })

  it('stays while it is the same person, and when who it is becomes known', () => {
    const follow = followAccount(() => client, fakeStorage({}))

    for (const id of [undefined, 'sam', undefined, 'sam']) {
      follow(id)
    }

    expect(me()).toBe('Sam')
  })

  it('leaves the picked slots for whoever picked them, also after a reload, and nobody else', () => {
    const storage = fakeStorage({ 'booking-basket:acme': '[1]', 'other': 'kept' })
    followAccount(() => client, storage)('sam')
    const samAgain = followAccount(() => client, storage)
    samAgain(null)
    samAgain('sam')
    expect(storage.getItem('booking-basket:acme')).toBe('[1]')

    followAccount(() => client, storage)('alex')

    expect(storage.getItem('booking-basket:acme')).toBeNull()
    expect(storage.getItem('other')).toBe('kept')
  })
})
