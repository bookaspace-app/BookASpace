import tailwindcss from '@tailwindcss/vite'
import { privatePaths, site } from './lib/site'

// How people sign in, decided when the app is built:
// - `clerk` when NUXT_PUBLIC_CLERK_PUBLISHABLE_KEY is set: accounts with Clerk, and organisations under /t/:slug
// - `legacy` otherwise: the phone number and Telegram code, and the old pages, until the switch to Clerk
// - `test` is for testing the pages in a browser without Clerk: always signed in, with a token that is never checked
const clerkPublishableKey = process.env['NUXT_PUBLIC_CLERK_PUBLISHABLE_KEY']
const authMode = process.env['NUXT_PUBLIC_AUTH_MODE'] === 'test' ? 'test' : clerkPublishableKey ? 'clerk' : 'legacy'

// Where the browser calls the API: `docker compose` sets services__api__http__0, and without it this is what `PORT=5204 ./kotlin run -m api` serves (HTTP only)
const api = process.env['services__api__http__0'] || 'http://localhost:5204'

// The address people give their AI assistant, which the home page and the guide only speak of if there is one. It is the API's MCP_RESOURCE_URL. Set it
// to nothing for an API that has MCP off. It is for people with accounts, so not for the old sign in.
const mcpUrl = authMode === 'legacy' ? '' : process.env['NUXT_PUBLIC_MCP_URL'] ?? `${api.replace(/\/+$/, '')}/mcp`

// Where the site is reached, for the addresses given to search engines and link previews: the canonical link, og:url, og:image and the
// sitemap. Set it for a build that is deployed anywhere else, such as staging.
const siteUrl = (process.env['NUXT_PUBLIC_SITE_URL'] || 'https://bookaspace.app').replace(/\/+$/, '')

// The pages behind a sign in are sent with noindex, as well as being left out of robots.txt (server/routes/robots.txt.ts)
const noindex = { headers: { 'X-Robots-Tag': 'noindex, nofollow' } }
const privateRouteRules = Object.fromEntries(privatePaths.flatMap(path => path.endsWith('/')
  ? [[`${path}**`, noindex]]
  : [[path, noindex], [`${path}/**`, noindex]]))

// https://nuxt.com/docs/api/configuration/nuxt-config
export default defineNuxtConfig({
  modules: [
    '@nuxt/content',
    '@nuxt/eslint',
    '@nuxt/icon',
    '@nuxt/image',
    '@nuxt/scripts',
    '@nuxt/test-utils',
    '@nuxtjs/color-mode',
    '@vueuse/nuxt',
    'shadcn-nuxt',
    // Only when there is a key for it, so nothing changes for the old sign in until the switch
    ...(authMode === 'clerk' ? ['@clerk/nuxt'] : []),
  ],
  // Every page is drawn in the browser (see routeRules), but the home page, which is drawn when the app is built
  ssr: true,

  // There is no server to check a session on: the app is static, and the API checks the token
  ...(authMode === 'clerk' ? { clerk: { skipServerMiddleware: true } } : {}),
  devtools: { enabled: false },

  app: {
    head: {
      htmlAttrs: { lang: 'en' },
      title: site.name,
      // What every page starts with, and all that crawlers and link previews that don't run JavaScript see of a page drawn in the browser.
      // The home page says more (pages/index.vue), and app.vue adds the canonical link and og:url for each page.
      meta: [
        { name: 'description', content: site.description },
        { name: 'application-name', content: site.name },
        { name: 'apple-mobile-web-app-title', content: site.name },
        // The paper it is drawn on, by day and by night (--background in assets/css/main.css)
        { name: 'theme-color', content: '#f1f4f7', media: '(prefers-color-scheme: light)' },
        { name: 'theme-color', content: '#0d1a3a', media: '(prefers-color-scheme: dark)' },
        { name: 'format-detection', content: 'telephone=no' },
        { property: 'og:site_name', content: site.name },
        { property: 'og:type', content: 'website' },
        { property: 'og:locale', content: 'en_US' },
        { property: 'og:title', content: site.title },
        { property: 'og:description', content: site.description },
        // Previews need the picture's full address
        { property: 'og:image', content: `${siteUrl}/og-image.png` },
        { property: 'og:image:type', content: 'image/png' },
        { property: 'og:image:width', content: '1200' },
        { property: 'og:image:height', content: '630' },
        { property: 'og:image:alt', content: site.imageAlt },
        { name: 'twitter:card', content: 'summary_large_image' },
        { name: 'twitter:title', content: site.title },
        { name: 'twitter:description', content: site.description },
        { name: 'twitter:image', content: `${siteUrl}/og-image.png` },
        { name: 'twitter:image:alt', content: site.imageAlt },
      ],
      link: [
        // The .ico is for browsers without SVG favicons; its sizes keep Chrome from picking it over the SVG
        { rel: 'icon', href: '/favicon.ico', sizes: '32x32' },
        { rel: 'icon', href: '/favicon.svg', type: 'image/svg+xml' },
        { rel: 'apple-touch-icon', href: '/apple-touch-icon.png' },
        { rel: 'manifest', href: '/site.webmanifest' },
      ],
      script: [
        {
          src: 'https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js?client=ca-pub-1586897931312395',
          crossorigin: 'anonymous',
          async: true,
        },
        {
          innerHTML: `
              (function(c,l,a,r,i,t,y){
              c[a]=c[a]||function(){(c[a].q=c[a].q||[]).push(arguments)};
              t=l.createElement(r);t.async=1;t.src="https://www.clarity.ms/tag/"+i;
              y=l.getElementsByTagName(r)[0];y.parentNode.insertBefore(t,y);
              })(window, document, "clarity", "script", "ra29xtmq6f");
          `,
          type: 'text/javascript',
        },
      ],
    },
  },

  css: ['@fontsource-variable/archivo/wdth.css', 'driver.js/dist/driver.css', '~/assets/css/main.css'],

  // `dark` on <html>, which the `dark:` variant and the tokens in assets/css/main.css go by
  colorMode: {
    classSuffix: '',
  },

  content: {
    experimental: { sqliteConnector: 'native' },
  },

  runtimeConfig: {
    public: {
      api,
      authMode,
      mcpUrl,
      siteUrl,
    },
  },

  routeRules: {
    // There is no server to check a session on: the app is drawn in the browser, and the API checks the token
    '/**': { ssr: false },
    // But the home page is drawn when the app is built, so what it says is in the HTML for search engines and link previews. What depends
    // on who is signed in is only drawn once it is in the browser (composables/home.ts).
    '/': { ssr: true, prerender: true },
    ...privateRouteRules,
  },
  compatibilityDate: '2024-11-01',

  nitro: {
    prerender: {
      // Written when the app is built, from server/routes
      routes: ['/robots.txt', '/sitemap.xml'],
    },
  },

  vite: {
    plugins: [tailwindcss()],
  },

  eslint: {
    config: {
      stylistic: true,
    },
  },

  icon: {
    clientBundle: {
      // Bundle the icons the app names, so they render without a round trip to the Iconify API. The components in components/ui import
      // theirs from @lucide/vue.
      scan: true,
    },
    // Under Tailwind's utilities, so that `size-4` on an <Icon> is what it says (where the layer is: assets/css/main.css)
    cssLayer: 'icons',
  },

  // Where the shadcn-vue components are: each is imported by its name (<Button>, <DialogContent>)
  shadcn: {
    prefix: '',
    componentDir: '~/components/ui',
  },
})
