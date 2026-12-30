// The timeline of an organization: where the bookings are drawn, what is asked for, and filtering. The browser is put in a time zone that
// isn't the organization's, to check that what is drawn is by the organization's clock.
import type { Page } from '@playwright/test'
import { expect, json, problem, test } from './support'
import type { Call, Table } from './support'

// Los Angeles, when the organization is in Singapore
test.use({ timezoneId: 'America/Los_Angeles', viewport: { width: 1200, height: 900 } })

const org = (role = 'Member') => ({
  slug: 'acme',
  name: 'Acme Studio',
  timeZone: 'Asia/Singapore',
  defaultCountryCode: '65',
  slotMinutes: 30,
  me: { memberId: 'm1', displayName: 'Sam Lee', role, notificationScope: 'None', phone: null },
})
const facilities = [
  { id: 'f-hall', name: 'Hall', category: 'Indoor' },
  { id: 'f-gym', name: 'Gym', category: 'Indoor' },
  { id: 'f-field', name: 'Field', category: 'Outdoor' },
]

/** Where the organization's wall clock is now. */
const wall = () => {
  const parts = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Singapore', year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' }).formatToParts(new Date())
  const get = (type: string) => Number(parts.find(p => p.type === type)!.value)
  return { year: get('year'), month: get('month'), day: get('day'), hour: get('hour'), minute: get('minute') }
}
/** A time in the organization, some days after today, as the moment it is. */
const at = (offset: number, hour: number, minute = 0) => {
  const today = wall()
  return new Date(Date.UTC(today.year, today.month - 1, today.day + offset, hour - 8, minute)).toISOString()
}
const booking = (id: string, facilityId: string, facilityName: string, start: string, end: string, title: string) => ({
  id, facilityId, facilityName, startDateTime: start, endDateTime: end, title, description: null, contactName: 'Sam Lee', contactPhone: '91234567',
  bookedBy: { memberId: 'm2', displayName: 'Robin Park', teamId: null }, updatedBy: null, canManage: false,
})

const bookings = [
  // Over a day ago, so not in the window at all
  booking('b-old', 'f-hall', 'Hall', at(-2, 9), at(-2, 10), 'Old'),
  booking('b-hall', 'f-hall', 'Hall', at(1, 10), at(1, 11), 'Circuit training'),
  booking('b-field', 'f-field', 'Field', at(1, 14), at(1, 16), 'Run'),
]

const table = (extra: Table = {}, role = 'Member'): Table => ({
  'GET /me': () => json({ id: 'a', name: 'Sam', email: null, memberships: [{ tenantSlug: 'acme', tenantName: 'Acme Studio', role, status: 'Active', displayName: 'Sam Lee' }] }),
  'GET /t/acme': () => json(org(role)),
  'GET /t/acme/facilities/bookable': () => json(facilities),
  'GET /t/acme/bookings': () => json(bookings),
  ...extra,
})

/** What was asked for: the days, as they are from midnight to midnight */
const asked = (calls: Call[]) => calls.filter(c => c.key === 'GET /t/acme/bookings').map(c => ({ from: new Date(c.query.from!), to: new Date(c.query.to!) }))
/** Whether a time in the organization has been asked for */
const hasAskedFor = (calls: Call[], time: string) => asked(calls).some(({ from, to }) => from <= new Date(time) && to > new Date(time))
/** The date there, some days after today */
const dateAt = (offset: number) => at(offset, 12).slice(0, 10)
const canvas = (page: Page) => page.getByRole('region', { name: 'Timeline' })
/** Scrolls by so many of the days that are drawn */
const scrollDays = async (page: Page, days: number) => {
  const { width } = (await page.locator('[data-day]').first().boundingBox())!
  await canvas(page).evaluate((el, by) => el.scrollBy({ left: by }), days * width)
}
/** Where an hour of a day is across the page */
const across = async (page: Page, date: string, hour: number) => {
  const box = (await page.locator(`[data-day="${date}"]`).boundingBox())!
  return box.x + hour / 24 * box.width
}

test.describe('where things are drawn', () => {
  test('the days asked for are from midnight in the organization, not in the browser', async ({ page, goto, api }) => {
    const calls = await api(table())

    await goto('/t/acme?days=7', { waitUntil: 'hydration' })

    await expect(page.getByRole('button', { name: /Hall: Circuit training/ })).toBeVisible()
    for (const { from, to } of asked(calls)) {
      expect(from.toISOString()).toMatch(/T16:00:00\.000Z$/)
      expect(to.toISOString()).toMatch(/T16:00:00\.000Z$/)
    }
    // All that is on the page, and what is just before and after it
    expect(hasAskedFor(calls, at(-1, 12))).toBe(true)
    expect(hasAskedFor(calls, at(8, 12))).toBe(true)
  })

  test('a booking is where its hour is in the organization', async ({ page, goto, api }) => {
    await api(table())

    await goto('/t/acme?days=7', { waitUntil: 'hydration' })

    const hall = page.getByRole('button', { name: /Hall: Circuit training/ })
    const field = page.getByRole('button', { name: /Field: Run/ })
    await expect(hall).toBeVisible()
    // Ten in the morning tomorrow, however far Singapore is from Los Angeles
    expect((await hall.boundingBox())!.x).toBeCloseTo(await across(page, dateAt(1), 10), 0)
    // From two until four in the afternoon
    const run = (await field.boundingBox())!
    expect(run.x).toBeCloseTo(await across(page, dateAt(1), 14), 0)
    expect(run.x + run.width).toBeCloseTo(await across(page, dateAt(1), 16), 0)
    // The facilities are under their kind
    await expect(page.getByText('Indoor', { exact: true })).toHaveCount(1)
    await expect(page.getByText('Outdoor', { exact: true })).toHaveCount(1)
  })

  test('now is where it is in the organization', async ({ page, goto, api }) => {
    await api(table())

    await goto('/t/acme?days=7', { waitUntil: 'hydration' })

    await expect(page.getByTestId('now-marker')).toBeVisible()
    const now = wall()
    const marker = (await page.getByTestId('now-marker').boundingBox())!.x
    expect(Math.abs(marker - await across(page, dateAt(0), now.hour + now.minute / 60))).toBeLessThan(2)
  })

  test('a booking opens', async ({ page, goto, api }) => {
    await api(table())
    await goto('/t/acme?days=7', { waitUntil: 'hydration' })

    await page.getByRole('button', { name: /Hall: Circuit training/ }).click()

    await expect(page).toHaveURL(/\/t\/acme\/bookings\/b-hall$/)
  })
})

test.describe('going along it', () => {
  test('it goes on ahead, asking for what is booked as it goes, and says where it is', async ({ page, goto, api }) => {
    const later = booking('b-later', 'f-gym', 'Gym', at(70, 10), at(70, 11), 'Finals')
    const calls = await api(table({ 'GET /t/acme/bookings': (_request, url) => json(new Date(url.searchParams.get('to')!) > new Date(at(70, 10)) ? [later] : bookings) }))
    await goto(`/t/acme?days=7&date=${dateAt(1)}`, { waitUntil: 'hydration' })
    await expect(page.getByRole('button', { name: /Hall: Circuit training/ })).toBeVisible()
    expect(hasAskedFor(calls, at(70, 10))).toBe(false)

    await scrollDays(page, 68)

    await expect(page.getByRole('button', { name: /Gym: Finals/ })).toBeVisible()
    await expect(page).toHaveURL(new RegExp(`date=${dateAt(69)}`))
    expect((await page.getByRole('button', { name: /Gym: Finals/ }).boundingBox())!.x).toBeCloseTo(await across(page, dateAt(70), 10), 0)
  })

  test('it goes back to what has been', async ({ page, goto, api }) => {
    await api(table())
    await goto(`/t/acme?days=7&date=${dateAt(1)}`, { waitUntil: 'hydration' })
    await expect(page.getByRole('button', { name: /Hall: Circuit training/ })).toBeVisible()

    await scrollDays(page, -4)

    await expect(page.getByRole('button', { name: /Hall: Old/ })).toBeVisible()
    await expect(page).toHaveURL(new RegExp(`date=${dateAt(-3)}`))
  })

  test('coming back to it is to where it was scrolled to', async ({ page, goto, api }) => {
    await api(table())
    await goto(`/t/acme?days=7&date=${dateAt(1)}`, { waitUntil: 'hydration' })
    await expect(page.getByRole('button', { name: /Hall: Circuit training/ })).toBeVisible()
    await scrollDays(page, 20)
    await expect(page).toHaveURL(new RegExp(`date=${dateAt(21)}`))

    // To the same page, as of now, and back
    await page.getByRole('link', { name: 'Bookings', exact: true }).click()
    await expect(page.getByTestId('now-marker')).toBeInViewport()
    await page.goBack()

    await expect(page).toHaveURL(new RegExp(`date=${dateAt(21)}`))
    await expect(page.locator(`[data-day="${dateAt(24)}"]`)).toBeInViewport()
  })

  test('there is no end to it, either way', async ({ page, goto, api }) => {
    await api(table())
    await goto('/t/acme?days=30', { waitUntil: 'hydration' })
    await expect(page.getByTestId('now-marker')).toBeVisible()

    // Further than there is of the canvas at any one time
    for (const [direction, times] of [[1, 10], [-1, 20]] as const) {
      for (let i = 0; i < times; i++) {
        await scrollDays(page, 90 * direction)
        await page.waitForTimeout(50)
      }
      await expect(page).toHaveURL(new RegExp(`date=${dateAt(900 * direction)}`))
      await expect(page.locator(`[data-day="${dateAt(900 * direction + 5)}"]`)).toBeInViewport()
    }

    await page.getByRole('button', { name: 'Today', exact: true }).click()
    await expect(page.getByTestId('now-marker')).toBeInViewport()
    await expect(page).not.toHaveURL(/date=/)
  })

  test('the days can be dragged along with a mouse', async ({ page, goto, api }) => {
    await api(table())
    await goto(`/t/acme?days=7&date=${dateAt(1)}`, { waitUntil: 'hydration' })
    await expect(page.getByRole('button', { name: /Hall: Circuit training/ })).toBeVisible()
    const { y } = (await page.locator('[data-day]').first().boundingBox())!

    await page.mouse.move(await across(page, dateAt(4), 12), y + 10)
    await page.mouse.down()
    await page.mouse.move(await across(page, dateAt(2), 12), y + 10, { steps: 5 })
    await page.mouse.up()

    await expect(page).toHaveURL(new RegExp(`date=${dateAt(3)}`))
  })

  test('the same day stays where it is when more days are fitted in', async ({ page, goto, api }) => {
    await api(table())
    await goto(`/t/acme?days=7&date=${dateAt(20)}`, { waitUntil: 'hydration' })
    await expect(page.locator(`[data-day="${dateAt(20)}"]`)).toBeVisible()

    await page.getByRole('combobox', { name: 'Days to show' }).click()
    await page.getByRole('option', { name: '14 days' }).click()

    await expect(page).toHaveURL(/days=14/)
    await expect(page.locator(`[data-day="${dateAt(33)}"]`)).toBeInViewport()
    await expect(page).toHaveURL(new RegExp(`date=${dateAt(20)}`))
  })

  test('with many days, pressing one looks closer at it', async ({ page, goto, api }) => {
    await api(table())
    await goto('/t/acme?days=14', { waitUntil: 'hydration' })
    await expect(page.getByRole('button', { name: /Hall: Circuit training/ })).toBeVisible()
    const { y, height } = (await page.locator('[data-facility="f-gym"]').boundingBox())!

    await page.mouse.click(await across(page, dateAt(5), 12), y + height / 2)

    await expect(page).toHaveURL(new RegExp(`date=${dateAt(5)}`))
    await expect(page.getByRole('combobox', { name: 'Days to show' })).toContainText('1 day')
    await expect(page.getByRole('region', { name: 'Your pick' })).toHaveCount(0)
  })

  test('a time can\'t be picked until it is known what is booked', async ({ page, goto, api }) => {
    const { promise: asking, resolve: answer } = Promise.withResolvers<undefined>()
    await api(table({ 'GET /t/acme/bookings': async () => {
      await asking
      return json(bookings)
    } }))
    await goto(`/t/acme?date=${dateAt(1)}`, { waitUntil: 'hydration' })
    await expect(page.getByTestId('unknown').first()).toBeVisible()
    const { y, height } = (await page.locator('[data-facility="f-gym"]').boundingBox())!
    const x = await across(page, dateAt(1), 9.25)

    await page.mouse.click(x, y + height / 2)
    await expect(page.getByRole('region', { name: 'Your pick' })).toHaveCount(0)

    answer(undefined)
    await expect(page.getByTestId('unknown')).toHaveCount(0)
    await page.mouse.click(x, y + height / 2)
    await expect(page.getByRole('region', { name: 'Your pick' })).toBeVisible()
  })

  test('where the timeline was goes to where it is', async ({ page, goto, api }) => {
    await api(table())

    await goto('/t/acme/timeline?days=3&facility=f-gym', { waitUntil: 'hydration' })

    await expect(page).toHaveURL(/\/t\/acme\?days=3&facility=f-gym$/)
    await expect(page.getByTitle('Show all facilities')).toBeVisible()
  })
})

test.describe('filtering', () => {
  test('a facility can be picked out, and put back', async ({ page, goto, api }) => {
    await api(table())
    await goto('/t/acme?days=7', { waitUntil: 'hydration' })
    await expect(page.getByRole('button', { name: /Hall: Circuit training/ })).toBeVisible()

    await page.getByRole('button', { name: 'Field', exact: true }).click()

    await expect(page.getByRole('button', { name: /Hall: Circuit training/ })).toHaveCount(0)
    await expect(page).toHaveURL(/facility=f-field/)
    await expect(page.getByRole('button', { name: /Field: Run/ })).toHaveCount(1)
    await expect(page.getByRole('button', { name: 'Gym', exact: true })).toHaveCount(0)

    await page.getByRole('button', { name: 'Clear filters' }).click()

    await expect(page.getByRole('button', { name: /Hall: Circuit training/ })).toBeVisible()
    await expect(page).not.toHaveURL(/facility=/)
  })

  test('facilities with nothing booked can be hidden', async ({ page, goto, api }) => {
    await api(table())
    await goto('/t/acme?days=7', { waitUntil: 'hydration' })
    await expect(page.getByRole('button', { name: 'Gym', exact: true })).toBeVisible()

    await page.getByRole('switch', { name: 'Only with bookings' }).click()

    await expect(page.getByRole('button', { name: 'Gym', exact: true })).toHaveCount(0)
    await expect(page.getByRole('button', { name: 'Field', exact: true })).toHaveCount(1)

    // And where nothing is booked, that is said, and there is still a way on
    await scrollDays(page, 30)
    await expect(page.getByText('Nothing is booked on these days')).toBeVisible()
    await scrollDays(page, -30)
    await expect(page.getByRole('button', { name: 'Field', exact: true })).toHaveCount(1)
  })

  test('what is in the address is what is filtered', async ({ page, goto, api }) => {
    await api(table())

    await goto('/t/acme?facility=f-gym&days=3', { waitUntil: 'hydration' })

    await expect(page.getByTitle('Show all facilities')).toBeVisible()
    await expect(page.getByRole('button', { name: 'Hall', exact: true })).toHaveCount(0)
  })
})

test('a facility that has gone is drawn with its bookings', async ({ page, goto, api }) => {
  await api(table({
    'GET /t/acme/bookings': () => json([booking('b-gone', 'f-old', 'Old hall', at(1, 9), at(1, 10), 'Lesson')]),
  }))

  await goto('/t/acme?days=7', { waitUntil: 'hydration' })

  await expect(page.getByRole('button', { name: /Old hall: Lesson/ })).toBeVisible()
  await expect(page.getByText('Other', { exact: true })).toHaveCount(1)
})

test.describe('picking a time', () => {
  const tomorrow = () => dateAt(1)
  const row = (page: Page, facility: string) => page.locator(`[data-facility="${facility}"]`)
  /** Where an hour of tomorrow is in a row */
  const spot = async (page: Page, facility: string, hour: number) => {
    const box = (await row(page, facility).boundingBox())!
    return { x: await across(page, tomorrow(), hour), y: box.y + box.height / 2 }
  }
  const open = async (page: Page, goto: (url: string, options: { waitUntil: 'hydration' }) => Promise<unknown>) => {
    await goto(`/t/acme?date=${tomorrow()}`, { waitUntil: 'hydration' })
    await expect(page.getByRole('button', { name: /Hall: Circuit training/ })).toBeVisible()
  }

  test('it opens on today by itself, and goes on to the day after', async ({ page, goto, api }) => {
    await api(table())
    await goto('/t/acme', { waitUntil: 'hydration' })
    await expect(page.getByTestId('now-marker')).toBeInViewport()

    await page.getByRole('button', { name: 'Later' }).click()

    await expect(page).toHaveURL(new RegExp(`date=${tomorrow()}`))
    await expect(page.getByRole('button', { name: /Hall: Circuit training/ })).toBeVisible()
    await expect(page.getByTestId('now-marker')).not.toBeInViewport()

    await page.getByRole('button', { name: 'Earlier' }).click()
    await expect(page.getByTestId('now-marker')).toBeInViewport()
  })

  test('pressing a free time picks an hour of it, which is gone on with', async ({ page, goto, api }) => {
    await api(table())
    await open(page, goto)

    const { x, y } = await spot(page, 'f-gym', 9.25)
    await page.mouse.click(x, y)

    const pick = page.getByRole('region', { name: 'Your pick' })
    await expect(pick).toContainText('Gym')
    await expect(pick.getByRole('combobox', { name: 'From' })).toHaveValue(at(1, 9))
    await expect(pick.getByRole('combobox', { name: 'Until' })).toHaveValue(at(1, 10))

    await pick.getByRole('button', { name: 'Continue' }).click()

    await expect(page).toHaveURL(/\/t\/acme\/book\/confirm$/)
    await expect(page.getByText('Gym').first()).toBeVisible()
  })

  test('what is picked stops at the next booking, and can\'t be made to go over it', async ({ page, goto, api }) => {
    await api(table())
    await open(page, goto)

    // The hall is booked from ten
    const { x, y } = await spot(page, 'f-hall', 9.75)
    await page.mouse.click(x, y)

    const pick = page.getByRole('region', { name: 'Your pick' })
    await expect(pick.getByRole('combobox', { name: 'From' })).toHaveValue(at(1, 9, 30))
    await expect(pick.getByRole('combobox', { name: 'Until' })).toHaveValue(at(1, 10))
    await expect(pick.getByRole('combobox', { name: 'Until' }).getByRole('option')).toHaveCount(1)
  })

  test('dragging picks as long as it is dragged, in either direction', async ({ page, goto, api }) => {
    await api(table())
    await open(page, goto)
    const pick = page.getByRole('region', { name: 'Your pick' })

    const from = await spot(page, 'f-gym', 12.1)
    const to = await spot(page, 'f-gym', 14.9)
    await page.mouse.move(from.x, from.y)
    await page.mouse.down()
    await page.mouse.move(to.x, to.y, { steps: 5 })
    await page.mouse.up()
    await expect(pick.getByRole('combobox', { name: 'From' })).toHaveValue(at(1, 12))
    await expect(pick.getByRole('combobox', { name: 'Until' })).toHaveValue(at(1, 15))

    await page.mouse.move(to.x, to.y)
    await page.mouse.down()
    await page.mouse.move(from.x, from.y, { steps: 5 })
    await page.mouse.up()
    await expect(pick.getByRole('combobox', { name: 'From' })).toHaveValue(at(1, 12))
    await expect(pick.getByRole('combobox', { name: 'Until' })).toHaveValue(at(1, 15))
  })

  test('more than one can be put in the list', async ({ page, goto, api }) => {
    await api(table())
    await open(page, goto)
    const pick = page.getByRole('region', { name: 'Your pick' })

    const first = await spot(page, 'f-gym', 9.25)
    await page.mouse.click(first.x, first.y)
    await pick.getByRole('button', { name: 'Add to list' }).click()
    await expect(row(page, 'f-gym').getByText('In your list')).toBeVisible()
    await expect(pick).toContainText('1 slot in your list')

    const second = await spot(page, 'f-field', 11.25)
    await page.mouse.click(second.x, second.y)
    await expect(pick.getByRole('button', { name: 'Continue with 2' })).toBeVisible()
  })

  test('pressing a booking opens it, and picks nothing', async ({ page, goto, api }) => {
    await api(table())
    await open(page, goto)

    await page.getByRole('button', { name: /Hall: Circuit training/ }).click()

    await expect(page).toHaveURL(/\/t\/acme\/bookings\/b-hall$/)
  })
})

test.describe('no facilities', () => {
  const empty: Table = { 'GET /t/acme/facilities/bookable': () => json([]), 'GET /t/acme/bookings': () => json([]) }

  test('an admin is told where to add them', async ({ page, goto, api }) => {
    await api(table(empty, 'Admin'))

    await goto('/t/acme', { waitUntil: 'hydration' })

    await expect(page.getByText('No facilities yet')).toBeVisible()
    await expect(page.getByRole('link', { name: 'Add facilities' })).toHaveAttribute('href', '/t/acme/admin/facilities')
  })

  test('a member is not sent somewhere they can\'t go', async ({ page, goto, api }) => {
    await api(table(empty))

    await goto('/t/acme', { waitUntil: 'hydration' })

    await expect(page.getByText('No facilities to book')).toBeVisible()
    await expect(page.getByRole('link', { name: 'Add facilities' })).toHaveCount(0)
  })
})

test('when the API can\'t say what is booked, why is said', async ({ page, goto, api }) => {
  await api(table({
    'GET /t/acme/bookings': () => problem(400, [{ name: 'to', reason: 'There are too many bookings in that window to show at once, so ask for a shorter one.', code: 'window-too-large' }]),
  }))

  await goto('/t/acme', { waitUntil: 'hydration' })

  // The app asks three more times before it gives up (plugins/vue-query.ts), which takes about seven seconds
  await expect(page.getByText('Couldn\'t load bookings')).toBeVisible({ timeout: 15_000 })
  await expect(page.getByText('There are too many bookings in that window')).toHaveCount(1)
})
