// The pages for accounts: getting started, making, picking, joining and claiming an organization, and the account page.
import { expect, json, noContent, problem, test } from './support'

const membership = (tenantSlug: string, tenantName: string, role = 'Member', status = 'Active') => ({ tenantSlug, tenantName, role, status, displayName: 'Sam Lee' })
const me = (memberships: ReturnType<typeof membership>[] = [], name = 'Sam Lee', email: string | null = null) => ({ id: 'a', name, email, memberships })

test.describe('getting started', () => {
  test('somebody in no organization is sent to get started, and their token is sent as a bearer', async ({ page, goto, api }) => {
    const calls = await api({ 'GET /Me': () => json(me()) })

    await goto('/', { waitUntil: 'hydration' })

    await expect(page).toHaveURL(/\/onboarding$/)
    expect(calls).toContainEqual(expect.objectContaining({ key: 'GET /Me', auth: 'Bearer test-token' }))
  })

  test('the address follows the name', async ({ page, goto, api }) => {
    await api({ 'GET /Me': () => json(me()) })
    await goto('/onboarding', { waitUntil: 'hydration' })

    await page.getByLabel('Name').first().fill('Acme Studio')

    await expect(page.getByPlaceholder('acme-company')).toHaveValue('acme-company')
  })

  test('making an organization says when the address is taken, and goes into it once made', async ({ page, goto, api }) => {
    const calls = await api({
      'GET /Me': () => json(me()),
      'POST /Tenants': (request) => {
        const body = request.postDataJSON()
        return body.slug === 'taken'
          ? problem(409, [{ name: 'slug', reason: 'That address is taken.', code: 'slug-taken' }])
          : json({ slug: body.slug, name: body.name, timeZone: body.timeZone }, 201)
      },
    })
    await goto('/onboarding', { waitUntil: 'hydration' })

    await page.getByLabel('Name').first().fill('Taken One')
    await page.getByPlaceholder('acme-company').fill('taken')
    await page.getByRole('button', { name: 'Make organization' }).click()
    await expect(page.getByText('That address is taken')).toBeVisible()

    await page.getByPlaceholder('acme-company').fill('harbour-company')
    // The message going away moves the button, so this submits from the field rather than chasing it
    await page.getByPlaceholder('acme-company').press('Enter')

    await expect(page).toHaveURL(/\/t\/harbour-company$/)
    const sent = calls.filter(c => c.key === 'POST /Tenants').at(-1)?.body
    expect(sent).toMatchObject({ name: 'Taken One', slug: 'harbour-company', timeZone: expect.any(String), defaultCountryCode: expect.stringMatching(/^\d+$/) })
  })
})

test.describe('picking an organization', () => {
  test('somebody in one goes straight in', async ({ page, goto, api }) => {
    await api({ 'GET /Me': () => json(me([membership('acme', 'Acme Studio', 'Admin')], 'Sam')) })

    await goto('/', { waitUntil: 'hydration' })

    await expect(page).toHaveURL(/\/t\/acme$/)
  })

  test('somebody in several picks one, and one they are waiting for is marked', async ({ page, goto, api }) => {
    await api({
      'GET /Me': () => json(me([
        membership('acme', 'Acme Studio', 'Admin'),
        membership('harbour', 'Harbour Club'),
        membership('ops', 'Ops Group', 'Member', 'Pending'),
      ], 'Sam')),
    })

    await goto('/', { waitUntil: 'hydration' })

    await expect(page).toHaveURL(/\/orgs$/)
    await expect(page.getByText('Waiting for approval').first()).toBeVisible()
  })
})

test.describe('joining with a link', () => {
  const token = 'goodtokengoodtokengoodtoken'

  test('asks to join with the name of the account, and says they are waiting for approval', async ({ page, goto, api }) => {
    const calls = await api({
      'GET /Me': () => json(me()),
      [`GET /Invites/${token}`]: () => json({ organizationName: 'Acme Studio', requiresApproval: true }),
      [`POST /Invites/${token}/Accept`]: () => json({ slug: 'acme', organizationName: 'Acme Studio', status: 'Pending' }),
    })
    await goto(`/join/${token}`, { waitUntil: 'hydration' })

    await expect(page.getByText('Join Acme Studio')).toBeVisible()
    await expect(page.getByLabel('Your name')).toHaveValue('Sam Lee')
    await page.getByRole('button', { name: 'Ask to join' }).click()

    await expect(page.getByText('You asked to join Acme Studio')).toBeVisible()
    expect(calls.find(c => c.key === `POST /Invites/${token}/Accept`)?.body).toMatchObject({ displayName: 'Sam Lee' })
  })

  test('an organization that has as many people as it can says why they are not in, and the link is still there to use', async ({ page, goto, api }) => {
    await api({
      'GET /Me': () => json(me()),
      [`GET /Invites/${token}`]: () => json({ organizationName: 'Acme Studio', requiresApproval: true }),
      [`POST /Invites/${token}/Accept`]: () => problem(403, [{ name: 'generalErrors', reason: 'An organisation can have 500 people. Remove somebody who isn\'t needed.', code: 'member-limit' }]),
    })
    await goto(`/join/${token}`, { waitUntil: 'hydration' })

    await page.getByRole('button', { name: 'Ask to join' }).click()

    await expect(page.getByText('This organization is full')).toBeVisible()
    await expect(page.getByRole('button', { name: 'Ask to join' })).toHaveCount(1)
  })

  test('a link that doesn\'t work says so', async ({ page, goto, api }) => {
    await api({ 'GET /Me': () => json(me()) })

    await goto('/join/badtokenbadtokenbadtokenbad', { waitUntil: 'hydration' })

    await expect(page.getByText('This link doesn\'t work')).toBeVisible()
  })

  test('a link pasted when getting started goes to it', async ({ page, goto, api }) => {
    await api({ 'GET /Me': () => json(me()) })
    await goto('/onboarding', { waitUntil: 'hydration' })

    await page.getByLabel('Link to join with').fill(`https://app.example/join/${token}`)
    await page.getByRole('button', { name: 'Join', exact: true }).click()

    await expect(page).toHaveURL(new RegExp(`/join/${token}$`))
  })
})

test.describe('claiming a member imported from the old version', () => {
  test('shows the Telegram link to open, and goes in by itself once claimed', async ({ page, goto, api }) => {
    let claimed = false
    await api({
      'GET /Me': () => json(me(claimed ? [membership('acme', 'Acme Studio')] : [], 'Sam')),
      'GET /Claims/acme': () => json({ organizationName: 'Acme Studio' }),
      'POST /Claims/acme/Start': () => json({ url: 'https://t.me/bookaspace_bot?start=claim_abc', expiresAt: new Date(Date.now() + 600_000).toISOString() }),
    })
    await goto('/claim/acme', { waitUntil: 'hydration' })

    await expect(page.getByText('Take over your place in Acme Studio')).toBeVisible()
    await page.getByRole('button', { name: 'Get my link' }).click()
    await expect(page.getByRole('link', { name: 'Open in Telegram' })).toHaveAttribute('href', 'https://t.me/bookaspace_bot?start=claim_abc')

    // As the bot would, once the link is opened in Telegram
    claimed = true
    await expect(page).toHaveURL(/\/t\/acme$/)
  })

  test('says when there is nothing to claim', async ({ page, goto, api }) => {
    await api({ 'GET /Me': () => json(me()) })

    await goto('/claim/other', { waitUntil: 'hydration' })

    await expect(page.getByText('There is nothing to take over here')).toBeVisible()
  })
})

test('the account page connects and disconnects Telegram', async ({ page, goto, api }) => {
  let linked = false
  await api({
    'GET /Me': () => json(me([], 'Sam Lee', 'sam@example.com')),
    'GET /Me/Telegram': () => json({ linked, linkedAt: linked ? new Date().toISOString() : null }),
    'POST /Me/Telegram/Link': () => json({ url: 'https://t.me/bookaspace_bot?start=abc', expiresAt: new Date(Date.now() + 600_000).toISOString() }),
    'DELETE /Me/Telegram': () => {
      linked = false
      return noContent()
    },
  })
  await goto('/account', { waitUntil: 'hydration' })

  await expect(page.getByText('sam@example.com').or(page.locator('input[value="sam@example.com"]')).first()).toBeVisible()
  await page.getByRole('button', { name: 'Connect Telegram' }).click()
  await expect(page.getByText('Press Start in Telegram')).toBeVisible()

  // As the bot would, once Start is pressed
  linked = true
  await expect(page.getByText('Connected').first()).toBeVisible()

  await page.getByRole('button', { name: 'Disconnect' }).click()
  await expect(page.getByRole('button', { name: 'Connect Telegram' })).toBeVisible()
})

test('the account page shows what each organization calls them, and they change it there', async ({ page, goto, api }) => {
  const places = [
    { ...membership('acme', 'Acme Studio'), displayName: 'Sam Lee', tenantStatus: 'Active' },
    { ...membership('harbour', 'Harbour Club'), displayName: 'Samantha Lee', tenantStatus: 'Active' },
    { ...membership('ops', 'Ops Group', 'Member', 'Pending'), displayName: 'Sam Lee', tenantStatus: 'Active' },
  ]
  const calls = await api({
    'GET /Me': () => json(me(places, 'Sam Lee', 'sam@example.com')),
    'GET /Me/Telegram': () => json({ linked: false, linkedAt: null }),
    'PUT /t/harbour/Me': (request) => {
      places[1]!.displayName = request.postDataJSON().displayName
      return json({ memberId: 'm', displayName: places[1]!.displayName, role: 'Member', notificationScope: 'None', phone: null })
    },
  })
  await goto('/account', { waitUntil: 'hydration' })

  await expect(page.getByText('Acme Studio · the name on your account')).toBeVisible()
  await expect(page.getByText('Harbour Club · only in this organization')).toBeVisible()
  // Somebody waiting to be let in can't change anything there yet
  await expect(page.getByRole('button', { name: 'Change your name in Ops Group' })).toHaveCount(0)

  await page.getByRole('button', { name: 'Change your name in Harbour Club' }).click()
  const input = page.getByRole('textbox', { name: 'Your name in Harbour Club' })
  await expect(input).toHaveValue('Samantha Lee')
  await page.getByRole('button', { name: 'Use the name on your account, Sam Lee' }).click()
  await expect(input).toHaveValue('Sam Lee')
  await expect(page.getByText('It\'s the name on your account, so it changes when that does.')).toBeVisible()
  await input.fill('Sam L.')
  await page.getByRole('button', { name: 'Save' }).click()

  await expect(page.getByText('Harbour Club · only in this organization')).toBeVisible()
  await expect(page.getByText('Sam L.', { exact: true })).toBeVisible()
  expect(calls).toContainEqual(expect.objectContaining({ key: 'PUT /t/harbour/Me', body: { displayName: 'Sam L.' } }))
})

test('the old phone number pages can\'t be reached', async ({ page, goto, api }) => {
  await api({ 'GET /Me': () => json(me()) })

  await goto('/booking', { waitUntil: 'hydration' })

  await expect(page).toHaveURL(/\/onboarding$/)
})
