// The home page as search engines and link previews see it: what is served, before any JavaScript runs. The page drawn in the browser is in
// smoke.spec.ts, where somebody signed in is taken from it to where they belong.
import { expect, problem, test } from './support'

const site = 'https://bookaspace.app'

test.describe('the home page, for crawlers', () => {
  test('is served with what it says, and with what search engines and link previews read', async ({ request }) => {
    const response = await request.get('/')
    expect(response.status()).toBe(200)
    const html = await response.text()

    expect(html).toMatch(/<html[^>]* lang="en"/)
    expect(html).toContain('<title>Book A Space: free, open source facility booking system</title>')
    expect(html).toMatch(/<h1[^>]*>[^]*The open source[^]*facility booking system[^]*<\/h1>/)
    expect(html).toContain('A room booking system everybody can use')
    // Both ways to have it, and where the code is
    expect(html).toContain('Free forever')
    expect(html).toContain('href="https://github.com/bookaspace-app/BookASpace"')
    // The answers are there while they are closed
    expect(html).toContain('made all at once or not at all')
    expect(html).toContain('a free plan that never expires')

    expect(html).toContain(`<link rel="canonical" href="${site}/">`)
    expect(html).toContain(`<meta property="og:url" content="${site}/">`)
    expect(html).toContain(`<meta property="og:image" content="${site}/og-image.png">`)
    expect(html).toContain('<meta name="twitter:card" content="summary_large_image">')
    expect(html).toMatch(/<meta name="description" content="[^"]{50,160}">/)
    expect(html).toContain('<meta name="robots" content="index, follow')
    expect(html).toContain('<link rel="manifest" href="/site.webmanifest">')
  })

  test('says what it is about as structured data', async ({ request }) => {
    const html = await (await request.get('/')).text()

    const json = /<script type="application\/ld\+json"[^>]*>(.*?)<\/script>/s.exec(html)?.[1]
    const types = (JSON.parse(json!)['@graph'] as { '@type': string }[]).map(node => node['@type'])
    expect(types).toEqual(expect.arrayContaining(['Organization', 'WebSite', 'WebPage', 'WebApplication', 'SoftwareSourceCode', 'FAQPage']))
  })

  test('says how to use it from an AI assistant, with the address to give it', async ({ request }) => {
    const html = await (await request.get('/')).text()

    expect(html).toContain('Book from your AI assistant')
    expect(html).toContain('id="faq-ai"')
    expect(html).toContain('claude mcp add --transport http --scope user bookaspace http://localhost:5204/mcp')

    const json = /<script type="application\/ld\+json"[^>]*>(.*?)<\/script>/s.exec(html)?.[1]
    const faq = (JSON.parse(json!)['@graph'] as { '@type': string, 'mainEntity'?: { name: string, acceptedAnswer: { text: string } }[] }[]).find(node => node['@type'] === 'FAQPage')
    for (const name of ['Claude', 'ChatGPT', 'Claude Code', 'VS Code']) {
      const answer = faq?.mainEntity?.find(question => question.name === `How do I add Book A Space to ${name}?`)
      expect(answer?.acceptedAnswer.text, name).toContain('http://localhost:5204/mcp')
    }
  })

  test('robots.txt keeps crawlers out of the pages behind a sign in, and points to the sitemap', async ({ request }) => {
    const robots = await (await request.get('/robots.txt')).text()
    expect(robots).toContain('Allow: /\n')
    expect(robots).toContain('Disallow: /t/\n')
    expect(robots).toContain('Disallow: /sign-in\n')
    expect(robots).toContain(`Sitemap: ${site}/sitemap.xml`)

    const sitemap = await request.get('/sitemap.xml')
    expect(sitemap.headers()['content-type']).toContain('xml')
    expect(await sitemap.text()).toContain(`<loc>${site}/</loc>`)
  })

  test('the pages behind a sign in are sent with noindex, and the home page isn\'t', async ({ request }) => {
    for (const path of ['/t/acme', '/sign-in', '/join/sometoken', '/account']) {
      expect((await request.get(path)).headers()['x-robots-tag'], path).toBe('noindex, nofollow')
    }

    expect((await request.get('/')).headers()['x-robots-tag']).toBeUndefined()
  })
})

test('the notice about AI assistants leads to the answer, and opens it', async ({ page, goto, api }) => {
  // The test build is always signed in, and only stays on the page when who that is can't be told
  await api({ 'GET /me': () => problem(400, []) })
  const mismatches: string[] = []
  page.on('console', message => /hydration/i.test(message.text()) && mismatches.push(message.text()))
  await goto('/', { waitUntil: 'hydration' })

  await page.getByRole('link', { name: 'See how to connect it' }).click()

  await expect(page).toHaveURL(/#faq-ai$/)
  await expect(page.locator('#faq-ai').getByText('sign in with your Book A Space account')).toBeVisible()

  await page.getByRole('button', { name: 'How do I add Book A Space to Claude?' }).click()
  await expect(page.getByRole('button', { name: 'Copy http://localhost:5204/mcp' })).toBeVisible()
  // The page drawn in the browser started out the same as the one in the HTML
  expect(mismatches).toEqual([])
})
