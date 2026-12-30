# BookASpace web app

A Nuxt 4 app, shown to people as "Book A Space", for the API in `api/` (Kotlin, at the root of the repository). Its pages are drawn in the browser, but the home page is drawn when the app is built (see
[The home page, and search engines](#the-home-page-and-search-engines)). Its API client is generated from the API's OpenAPI document with
[Kubb](https://kubb.dev): start the API (`PORT=5204 ./kotlin run -m api` in the repository root, with the settings in the [README](../README.md#get-started)), then `pnpm codegen` (or `OPENAPI_URL=<file or address> pnpm codegen`), and commit what it writes to `api/` here. The OpenAPI document is
a file in the API's sources, `api/resources/openapi/v1.json` in the repository root, so a change to an endpoint changes that file first.

## How people sign in

This is decided when the app is **built**, from the environment (see `nuxt.config.ts`):

| Build | Set | Sign in | Pages |
|---|---|---|---|
| `legacy` | nothing | phone number and a code on Telegram | the old pages: `/booking`, `/profile` and so on |
| `clerk` | `NUXT_PUBLIC_CLERK_PUBLISHABLE_KEY` | Clerk, with the token sent to the API as a bearer | pages for accounts and organizations: `/sign-in`, `/orgs`, `/onboarding`, `/join/:token`, `/claim/:slug`, `/account`, `/t/:slug/...` |
| `test` | `NUXT_PUBLIC_AUTH_MODE=test` | none: always signed in, with a token the API would refuse | as `clerk`, for `pnpm test:e2e` |

The old pages are still what is deployed until the switch to Clerk, and each build only reaches its own pages: the others go back to `/`. What decides
where somebody goes once they are signed in is `GET /me`: straight into their organization if they have one, to pick from if they have several, and to get started
if they have none. Everything that belongs to an organization is under `/t/:slug`, so what is cached for one cannot be shown in another.

`@clerk/nuxt` is only added to a build with a key, and the app reads what Clerk says through `composables/session.ts` and `plugins/clerk-session.client.ts`, so
nothing else in the app, or in the download for the old pages, depends on it. Clerk's session token needs `email` and `name` as custom claims (see the
[Cutover 2 runbook](../docs/runbooks/cutover-2-accounts.md)).

## The home page, and search engines

Every page is drawn in the browser (`'/**': { ssr: false }` in `routeRules`), as there is no server to check a session on, but the home page, which is
drawn when the app is built (`'/': { ssr: true, prerender: true }`). So what it says, its metadata, and its structured data are in its HTML, for search engines and
link previews that do not run JavaScript. It is the same page for everyone: what depends on who is signed in (the buttons, in `composables/home.ts`, and
taking somebody signed in to their organization, `components/home/redirect.vue`) is only looked at once it is in the browser, after the page drawn there
has caught up with the HTML. Keep anything that reads the session, `localStorage` or the API on that page behind `useMounted` or `<ClientOnly>`, or it
will not match the HTML (and the build will call the API).

| What | Where |
|---|---|
| The name, title, description, the picture's alt text, and where the code is on GitHub | `lib/site.ts` |
| What every page starts with: description, Open Graph, Twitter cards, icons, the manifest | `app.head` in `nuxt.config.ts` |
| How to connect AI assistants, which `/t/:slug/guide` shows too, with the address in `NUXT_PUBLIC_MCP_URL` (the API's and `/mcp` when it is not set, and nothing about assistants when it is empty) | `lib/ai-assistants.ts` |
| The canonical link and `og:url` of each page, and `Page \| Book A Space` titles | `app.vue` |
| The home page's title, `robots`, and structured data (Organization, WebSite, WebPage, WebApplication, SoftwareSourceCode, FAQPage) | `pages/index.vue` |
| `robots.txt` and `sitemap.xml`, written when the app is built | `server/routes/` |
| `X-Robots-Tag: noindex` for the pages behind a sign in, and keeping crawlers out of them | `privatePaths` in `lib/site.ts` |
| The picture link previews show (1200 by 630), the icons, and the manifest | `public/og-image.png`, `public/icon-*.png`, `public/site.webmanifest` |

The addresses given to search engines and previews start with `NUXT_PUBLIC_SITE_URL` (`https://bookaspace.app` when it is not set), when the app is built:
set it for a build deployed anywhere else, such as staging. `e2e/home.spec.ts` checks what is served, as a crawler sees it.

## Pages of an organization

Everything under `/t/:slug`, in the organization's time zone (not the browser's: a day, or a slot on the half hour, is one where the facilities are).

| Address | For | What |
|---|---|---|
| `/t/:slug` | everyone in it | the timeline: a row for each facility, along days that go on for as long as they are scrolled, either way |
| `/t/:slug/list` | everyone in it | the bookings by day, to come or past, filtered by words, by facility, and only mine |
| `/t/:slug/bookings/:id` | everyone in it | one booking, changed or cancelled by whoever may |
| `/t/:slug/book`, `/t/:slug/book/confirm` | everyone in it | pick a slot on the calendar, or several facilities and days with the builder, then confirm with a contact |
| `/t/:slug/timeline` | everyone in it | goes to `/t/:slug`, for links from when the timeline was here |
| `/t/:slug/guide` | everyone in it | how to book, with the walkthrough of the booking page a press away |
| `/t/:slug/admin/settings` | admins | name, time zone, calling code, shortest booking, whether people wait to be let in, and turning off claiming from before accounts |
| `/t/:slug/admin/teams`, `.../facilities` | admins | what people belong to, and what they can book |
| `/t/:slug/admin/members` | admins | letting in, turning away, changing, removing and adding by phone number |
| `/t/:slug/admin/invites` | admins | links to join with, shown once when they are made |
| `/t/:slug/admin/audit` | admins | the history: what has been done to the organization, the latest first, a page at a time |
| `/t/:slug/admin/settings` (lower down) | admins | a copy of the organization's data as a file, and deleting it: by typing its address, and taken back until it is deleted for good |
| `/account` | everyone | the name on their account (changed with Clerk) and what each organization calls them (changed there), a copy of what is kept about them as a file, and connecting Telegram |

An admin who opens an organization with nothing in it is shown a checklist (`components/tenant/setup-checklist.vue`). A member who reaches an admin page by its address
is told it is for admins (`components/tenant/admin-gate.vue`), and nothing is asked of the API for them.

Learning to book (`composables/booking-help.ts`, `components/booking-help/`, and `pages/t/[slug]/guide.vue`):

- The booking page walks through itself the first time it is opened, and again from its help menu: at one step it asks for a time to be dragged out on the real
  calendar, and goes on by itself once it is. It is driver.js, and the steps find the page by `#facility-type`, `#booking-calendar`, `#booking-summary`,
  `#book-multiple` and `#confirm-selection`, so keep those ids.
- It watches presses on the calendar (`lib/struggle.ts`), and offers help to whoever looks stuck: clicks or taps that pick nothing, a finger let go after holding
  without dragging (vue-cal waits half a second before a finger can drag), or somebody who has never picked a time not picking one for a while.
- A member new to booking is pointed to the guide from the bookings page (`components/tenant/welcome.vue`). What has been seen is kept in the browser
  (`bookaspace:booking-tour-done`, `bookaspace:picked-a-time`, `bookaspace:welcome-hidden`). The old build's booking page has the walkthrough and the help too. `plugins/storage-keys.client.ts` copies keys saved under earlier names (`fbs:*`, `custom-pocs`) to the current ones.

Where the code is:

- `lib/slots.ts` and `lib/timeline.ts` are the time zone logic, and have no Nuxt in them. They are in `lib/` and not `utils/` **on purpose**: everything in `utils/` and
  `composables/` is auto-imported, and these names (`planSlots`, `findClashes`, `wholeDay` ...) are those of the pages of the old build, which would be handed the
  wrong ones. Import them by name.
- `composables/tenant.ts` has what every page of an organization asks of it (`useTenant`, the formatters for its zone, `invalidateUnder`).
- `composables/api.ts` reads what the API says when it refuses: `getErrorReasons`, `getErrorCodes`, and `getFieldErrors` for forms (put in with `setErrors` of `<AppForm>`).

## How it looks

An architect's drawing: ink on drafting paper, or a blueprint in dark mode. The components are [shadcn-vue](https://www.shadcn-vue.com)'s, in `components/ui/`, and
are ours to change; `pnpm dlx shadcn-vue@latest add <name>` adds one, which then needs its corners and shadows taken off. What is made of them for this app is in
`components/app/`: `<AppPage>`, `<AppForm>` and `<AppField>`, `<AppPicker>` (a list that can be searched), and the sidebar. The list and the
timeline of bookings are in `components/schedule/`, for both ways of signing in. The timeline (`board.vue`) has no end: it is a canvas of 800 days that is moved along
before an edge of it is reached, with only the days around those on show drawn, and bookings are asked for in stretches of 14 days (`composables/tenant-schedule.ts`).

- **Depth means one thing: press this.** The main action of a page is a solid (`.solid` in `assets/css/solid.css`, which the `default` `<Button>` has on it), and
  menus, dialogs and toasts lie on top. Other buttons are flat, and `outline` ones lift when they are pointed at. All else is flat, with
  lines in ink between the parts of the window and in pencil (`border-border`) between rows. `hatched` is for what is past, or cannot be had.
- **A booking is flat, and as long as it is.** Ink is the caller's own, grey is somebody else's and orange is what is being picked, on the timeline, the calendar
  and the list alike.
- **No boxes in boxes.** A page in the app's shell is a sheet with a frame already, so nothing on it has one: lists go from edge to edge (`bleed`) with lines between
  their rows, sections have a title and a line, and avatars, badges and alerts are a colour with no outline. Only a page with no shell, such as `/orgs`, has cards.
- **A page is one bar and its contents.** What narrows the page down goes in the bar (`#tools` of `<AppPage>`), and pages that belong together are tabs in it
  (`tabs`, from `composables/tenant-pages.ts`) with one link in the menu.
- **Nothing is rounded**, and there are no gradients and no blurred shadows.
- **Orange is a fill**, for the main action and what is picked, with ink on it. It is too light to read as text on paper.
- Headings are `type-display` (the name of a page) and `type-title`. Colours are the tokens at the top of `assets/css/main.css`, for both modes: use those names, not
  colours of Tailwind's.
- Icons are `<Icon name="lucide:...">`, and what has been done is said with `toast` from `vue-sonner`.

### How it reads

Plain words, short sentences and one name for each thing:

- **Approve, decline, restore** for people. **Create, revoke** for invite links. **Sync, connect, disconnect** for Google Calendar and Telegram.
- A **slot** is a time in the list, and slots **conflict**. A booking has a **title** and a **point of contact**.
- The guided help is **the tour**. Somebody who manages an organization is an **admin**. The product is **Book A Space**.
- A button says what it does (`Delete team`, `Keep team`), and a message says what went wrong and what to do next, without "please".
- Titles, labels and toasts have no full stop. Sentences do.

## Checks

```bash
pnpm lint
pnpm test                       # the time zone logic, with no browser
pnpm build                      # the build that is deployed until the switch
pnpm test:e2e                   # the pages for accounts in a browser, with the API answered by the tests
pnpm exec playwright install chromium   # once, for the last
```

The browser tests use [Nuxt's test utils with the Playwright test runner](https://nuxt.com/docs/getting-started/testing#testing-with-playwright-test-runner).
`pnpm test:e2e` builds the app for `test` and serves it once (`webServer` in `playwright.config.ts`), and the tests in `e2e/*.spec.ts` go to it with
`goto(path, { waitUntil: 'hydration' })` from `@nuxt/test-utils/playwright`. Each test answers the API's calls itself with the `api` fixture in
`e2e/support.ts`, which also lists the calls the app made:

```ts
test('somebody in one organization goes straight in', async ({ page, goto, api }) => {
  const calls = await api({ 'GET /me': () => json({ id: 'a', name: 'Sam', email: null, memberships: [/* ... */] }) })
  await goto('/', { waitUntil: 'hydration' })
  await expect(page).toHaveURL(/\/t\/acme$/)
})
```

`pnpm test:e2e e2e/smoke.spec.ts` runs one file, `--ui` opens them in Playwright's UI, and a test that fails keeps a trace and a screenshot in
`test-results/` (`pnpm exec playwright show-trace <trace.zip>`).

There is a file of tests for each part: `smoke` (signing in, and making, joining and claiming an organization), `tenant` (the bookings), `booking` (making
them), `timeline`, and one for each of the admin pages. Those of the admin pages keep what they are told in a small fake of the API with its rules in it (the last
admin, names that are taken, and so on), and answer the paths with an id in them by pattern (`Routes` in `e2e/support.ts`).

Some of them put the browser in a time zone that is not the organization's (`test.use({ timezoneId: 'America/Los_Angeles' })`, when it is in Singapore), and that
is the point: check what is drawn, and what is sent to the API, is by the organization's clock. When you write one, know that:

- `<AppForm>` puts what the API said of a field away as soon as the field is changed, and says what is wrong with a field once it has been changed and left. After a
  refusal, the first field it is about has the focus.
- While a modal closes, the page behind it is hidden from queries by role: wait for it to be gone (`await expect(dialog).toHaveCount(0)`) first.
- `<Select>` and `<AppPicker>` are both a `combobox` by role, with the options in a `listbox`. The picker's list has a search field in it.

## Run it

From the repository root, install the packages once, and start the development server on http://localhost:3000:

```bash
pnpm install
pnpm --filter bookaspace-web dev
```

`docker compose up --build` starts it too, with the API and the database. The package is `bookaspace-web`. Its other scripts are in `package.json`: `build`, `generate`, `preview`, `codegen`, `lint`, `test` and `test:e2e`.
