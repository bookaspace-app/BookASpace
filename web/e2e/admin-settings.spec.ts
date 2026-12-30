// The settings of an organization, for its admins: what is shown, what is sent, and what the API says when it can't.
import { expect, json, problem, test } from './support'
import type { Call, Table } from './support'

const org = (role = 'Admin') => ({
  slug: 'acme',
  name: 'Acme Studio',
  timeZone: 'Asia/Singapore',
  defaultCountryCode: '65',
  slotMinutes: 30,
  me: { memberId: 'm1', displayName: 'Sam Lee', role, notificationScope: 'None', phone: null },
})
const settings = (extra = {}) => ({ name: 'Acme Studio', timeZone: 'Asia/Singapore', defaultCountryCode: '65', slotMinutes: 30, requireApproval: false, claimingEnabled: true, ...extra })
const calendar = (extra = {}) => ({ status: 'None', calendarId: null, lastError: null, verificationExpiresAt: null, serviceAccountEmail: 'sync@example.iam.gserviceaccount.com', ...extra })

const table = (role = 'Admin', extra: Table = {}): Table => ({
  'GET /me': () => json({ id: 'a', name: 'Sam', email: null, memberships: [{ tenantSlug: 'acme', tenantName: 'Acme Studio', role, status: 'Active', displayName: 'Sam Lee' }] }),
  'GET /t/acme': () => json(org(role)),
  'GET /t/acme/settings': () => json(settings()),
  'GET /t/acme/calendar': () => json(calendar()),
  ...extra,
})
/** Saving answers with what was sent, and claiming as it was when it was left out */
const saving: Table = {
  'PUT /t/acme/settings': (request) => {
    const body = request.postDataJSON()
    return json(settings({ ...body, claimingEnabled: body.claimingEnabled ?? true }))
  },
}

const puts = (calls: Call[]) => calls.filter(c => c.key === 'PUT /t/acme/settings')

test('the settings are shown, and there is nothing to save until something is changed', async ({ page, goto, api }) => {
  await api(table())

  await goto('/t/acme/admin/settings', { waitUntil: 'hydration' })

  await expect(page.getByLabel('Name', { exact: true })).toHaveValue('Acme Studio')
  // The address can't be changed
  await expect(page.getByLabel('Address')).toBeDisabled()
  await expect(page.getByLabel('Address')).toHaveValue('/t/acme')
  await expect(page.getByRole('button', { name: 'Save' })).toBeDisabled()
})

test('a change can be undone', async ({ page, goto, api }) => {
  await api(table())
  await goto('/t/acme/admin/settings', { waitUntil: 'hydration' })

  await page.getByLabel('Name', { exact: true }).fill('Design team Coy')
  await expect(page.getByRole('button', { name: 'Save' })).toBeEnabled()
  await page.getByRole('button', { name: 'Undo' }).click()

  await expect(page.getByLabel('Name', { exact: true })).toHaveValue('Acme Studio')
  await expect(page.getByRole('button', { name: 'Save' })).toBeDisabled()
})

test('what was changed is sent, and claiming is left out when it is not turned off', async ({ page, goto, api }) => {
  const calls = await api(table('Admin', saving))
  await goto('/t/acme/admin/settings', { waitUntil: 'hydration' })

  await page.getByLabel('Name', { exact: true }).fill('Design team Coy')
  await page.getByRole('combobox', { name: 'Shortest booking' }).click()
  await page.getByRole('option', { name: '15 minutes' }).click()
  await page.getByRole('switch', { name: 'Approve new members' }).click()
  await page.getByRole('button', { name: 'Save' }).click()

  await expect(page.getByText('Saved', { exact: true }).first()).toBeVisible()
  const sent = puts(calls).at(-1)!.body
  expect(sent).toMatchObject({ name: 'Design team Coy', slotMinutes: 15, requireApproval: true, timeZone: 'Asia/Singapore', defaultCountryCode: '65' })
  expect(sent).not.toHaveProperty('claimingEnabled')
  // It is saved, and there is nothing more to save
  await expect(page.getByRole('button', { name: 'Save' })).toBeDisabled()
})

test.describe('claiming a place from the previous version', () => {
  test('turning it off is sent', async ({ page, goto, api }) => {
    const calls = await api(table('Admin', saving))
    await goto('/t/acme/admin/settings', { waitUntil: 'hydration' })

    await page.getByRole('switch', { name: 'End claims from the previous version' }).click()
    await page.getByRole('button', { name: 'Save' }).click()

    await expect(page.getByText('Saved', { exact: true }).first()).toBeVisible()
    expect(puts(calls).at(-1)!.body.claimingEnabled).toBe(false)
  })

  test('once it is off, it can\'t be turned on again', async ({ page, goto, api }) => {
    await api(table('Admin', { 'GET /t/acme/settings': () => json(settings({ claimingEnabled: false })) }))

    await goto('/t/acme/admin/settings', { waitUntil: 'hydration' })

    await expect(page.getByText('Claims from the previous version have ended.')).toBeVisible()
    await expect(page.getByRole('switch', { name: 'End claims from the previous version' })).toHaveCount(0)
  })
})

test('what is wrong is said before anything is sent, and what the API says after it is, by the field', async ({ page, goto, api }) => {
  const calls = await api(table('Admin', {
    'PUT /t/acme/settings': () => problem(400, [{ name: 'timeZone', reason: 'That is not a time zone this server knows.', code: 'invalid' }]),
  }))
  await goto('/t/acme/admin/settings', { waitUntil: 'hydration' })

  await page.getByLabel('Name', { exact: true }).fill('A')
  await page.getByRole('button', { name: 'Save' }).click()
  await expect(page.getByText('Enter a name of 2 to 100 characters.')).toBeVisible()
  expect(puts(calls)).toHaveLength(0)

  await page.getByLabel('Name', { exact: true }).fill('Design team Coy')
  // The form looks at what was typed as it is typed, and is not pressed on until it has
  await expect(page.getByText('Enter a name of 2 to 100 characters.')).toHaveCount(0)
  await page.getByRole('button', { name: 'Save' }).click()
  await expect(page.getByText('That is not a time zone this server knows.')).toBeVisible()
})

test('a calendar is asked for with its id, and the code is then what is sent', async ({ page, goto, api }) => {
  const calls = await api(table('Admin', {
    'POST /t/acme/calendar': request => json(calendar({ status: 'Pending', calendarId: request.postDataJSON().calendarId, verificationExpiresAt: new Date(Date.now() + 15 * 60_000).toISOString() })),
    'POST /t/acme/calendar/confirm': () => json(calendar({ status: 'Active', calendarId: 'team@group.calendar.google.com' })),
  }))
  await goto('/t/acme/admin/settings', { waitUntil: 'hydration' })

  await expect(page.getByText('sync@example.iam.gserviceaccount.com')).toBeVisible()
  await page.getByRole('button', { name: 'Connect calendar' }).click()
  await expect(page.getByText('Enter the calendar\'s full ID')).toBeVisible()
  expect(calls.filter(c => c.key === 'POST /t/acme/calendar')).toHaveLength(0)

  await page.getByLabel('Calendar ID').fill('team@group.calendar.google.com')
  // The form looks at the field again once it is left, and is not pressed on until it has
  await page.getByLabel('Calendar ID').blur()
  await expect(page.getByText('Enter the calendar\'s full ID')).toHaveCount(0)
  await page.getByRole('button', { name: 'Connect calendar' }).click()
  await expect(page.getByText('We added an event with a code to your calendar', { exact: true }).first()).toBeVisible()
  expect(calls.filter(c => c.key === 'POST /t/acme/calendar').at(-1)!.body).toEqual({ calendarId: 'team@group.calendar.google.com' })

  await page.getByLabel('Code', { exact: true }).fill('ab23cdef')
  await page.getByRole('button', { name: 'Confirm code' }).click()
  await expect(page.getByText('Google Calendar connected', { exact: true }).first()).toBeVisible()
  expect(calls.filter(c => c.key === 'POST /t/acme/calendar/confirm').at(-1)!.body).toEqual({ code: 'ab23cdef' })
  await expect(page.getByRole('button', { name: 'Disconnect' })).toBeVisible()
})

test('copying to a calendar can be stopped', async ({ page, goto, api }) => {
  const calls = await api(table('Admin', {
    'GET /t/acme/calendar': () => json(calendar({ status: 'Active', calendarId: 'team@group.calendar.google.com' })),
    'DELETE /t/acme/calendar': () => ({ status: 204, body: '' }),
  }))
  await goto('/t/acme/admin/settings', { waitUntil: 'hydration' })

  await expect(page.getByText('team@group.calendar.google.com')).toBeVisible()
  await page.getByRole('button', { name: 'Disconnect' }).click()

  await expect(page.getByText('Google Calendar disconnected', { exact: true }).first()).toBeVisible()
  expect(calls.map(c => c.key)).toContain('DELETE /t/acme/calendar')
  await expect(page.getByRole('button', { name: 'Connect calendar' })).toBeVisible()
})

test('a member is told it is for admins, and nothing of the settings is asked for', async ({ page, goto, api }) => {
  const calls = await api(table('Member'))

  await goto('/t/acme/admin/settings', { waitUntil: 'hydration' })

  await expect(page.getByText('Admins only')).toBeVisible()
  expect(calls.map(c => c.key)).not.toContain('GET /t/acme/settings')
  // No admin links in the sidebar
  await expect(page.getByRole('link', { name: 'Settings' })).toHaveCount(0)
})
