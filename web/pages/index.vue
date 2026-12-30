<script setup lang="ts">
import type { HomeLink } from '~/composables/home'
import { site } from '~/lib/site'

definePageMeta({
  layout: 'marketing',
})

// This page is drawn when the app is built (see routeRules in nuxt.config.ts), so everything here is in its HTML for search engines
// and link previews. What depends on who is signed in is in useHomeLinks, and the way out for somebody signed in is only drawn in the browser.
const accounts = usesAccounts()
const { primary } = useHomeLinks()
const { siteUrl } = useRuntimeConfig().public

const github: HomeLink = {
  label: 'View the code on GitHub',
  to: site.repository,
  icon: 'simple-icons:github',
  variant: 'outline',
  external: true,
}

const features = [
  {
    title: 'See what\'s available at a glance',
    description: 'A timeline of every facility, by the day or the week, grouped by type. Spot an open slot in seconds instead of asking around.',
    icon: 'lucide:calendar-range',
  },
  {
    title: 'Drag to book',
    description: 'Drag across an open stretch of the calendar, add the details, and it\'s booked. A built-in walkthrough shows new people how.',
    icon: 'lucide:mouse-pointer-click',
  },
  {
    title: 'No double bookings',
    description: 'Every booking is checked against the ones already made, so a facility is never booked twice for the same time.',
    icon: 'lucide:shield-check',
  },
  {
    title: 'Book several at once',
    description: 'Pick several facilities and days in one go. They\'re booked together, or not at all if any of them clashes.',
    icon: 'lucide:layers',
  },
  {
    title: 'Telegram notifications',
    description: 'Hear about new, changed and cancelled bookings on Telegram, for your own team or the whole organization.',
    icon: 'simple-icons:telegram',
  },
  {
    title: 'Google Calendar sync',
    description: 'Copy every booking to your organization\'s Google Calendar, and keep it up to date as bookings change.',
    icon: 'lucide:calendar-sync',
  },
]

// The two ways to have it, which is the same code either way
const hosting = [
  {
    title: 'Hosted for you',
    badge: 'Free forever',
    description: 'Sign up at bookaspace.app and create your organization. We run the servers.',
    points: [
      'A free plan that never expires',
      'Nothing to install or update',
    ],
  },
  {
    title: 'On your own servers',
    badge: 'Open source',
    description: 'The code for the API and the web app is on GitHub. Run it on your own infrastructure, so your data stays with you, and change it as you need.',
    points: [
      'The API comes with a Dockerfile and stores its data in TiDB',
      'You set the limits on facilities, members and bookings',
      'The README covers setup and deployment',
    ],
  },
]

const steps = [
  {
    title: 'Create your organization',
    description: 'Give it a name and an address, pick its time zone, and you\'re its first admin.',
  },
  {
    title: 'Add facilities and people',
    description: 'List what can be booked, group people into teams, and share an invite link to bring them in.',
  },
  {
    title: 'Start booking',
    description: 'Everyone sees what\'s available and books it from a phone, tablet or computer, with nothing to install.',
  },
]

const adminTools = [
  {
    title: 'Teams and roles',
    description: 'Group people into teams, and choose who can manage facilities, people and settings.',
  },
  {
    title: 'Invite links with approval',
    description: 'People join with a link, instantly or once an admin approves them.',
  },
  {
    title: 'A full history',
    description: 'See who changed what, and when, in the organization\'s audit history.',
  },
  {
    title: 'Your data, any time',
    description: 'Download a copy of everything kept about your organization whenever you need it.',
  },
  {
    title: 'Your time zone',
    description: 'Bookings follow the organization\'s clock, wherever people book from.',
  },
]

const useCases = [
  {
    title: 'Schools and universities',
    icon: 'lucide:school',
    description: 'Classrooms, labs, lecture theatres, studios and halls, shared fairly between departments, clubs and student groups.',
  },
  {
    title: 'Sports clubs and leisure',
    icon: 'lucide:volleyball',
    description: 'Courts, pitches, pools and gyms, booked by teams and members without the clashes.',
  },
  {
    title: 'Offices and coworking',
    icon: 'lucide:presentation',
    description: 'Meeting rooms, focus booths and event spaces for teams that share a floor or a building.',
  },
  {
    title: 'Teams and associations',
    icon: 'lucide:wrench',
    description: 'Workshops, training rooms and meeting spaces shared between teams, with every booking planned and on the record.',
  },
  {
    title: 'Communities and residences',
    icon: 'lucide:party-popper',
    description: 'Function rooms, multipurpose halls and barbecue pits for residents and community groups.',
  },
  {
    title: 'Churches and non-profits',
    icon: 'lucide:church',
    description: 'Halls, rooms and studios shared between ministries, volunteers and programmes.',
  },
]

const faqs = [
  {
    label: 'What is Book A Space?',
    content: 'Book A Space is an open source facility booking system for organizations that share spaces. Members see what\'s available and book rooms, courts, halls and other facilities in a few taps, and admins decide what can be booked and who can book it. You can host it yourself, or use the hosted version on its free plan.',
  },
  {
    label: 'Is Book A Space free?',
    content: 'Yes. The hosted version has a free plan that never expires, and the code is free to download and run on your own servers.',
  },
  {
    label: 'Is Book A Space open source?',
    content: 'Yes. The code for the API and the web app is public on GitHub, at github.com/bookaspace-app/BookASpace. You can run it yourself and change it to fit how your organization books.',
  },
  {
    label: 'Can I self-host Book A Space?',
    content: 'Yes. The API is a Kotlin app with a Dockerfile, the web app is built with Nuxt, and everything is stored in a TiDB database. You will also need a Telegram bot for notifications and a Clerk account for sign-in. The README on GitHub covers setup and deployment, and when you host it yourself you set your own limits on facilities, members and bookings.',
  },
  {
    label: 'Do I have to host it myself?',
    content: 'No. Book A Space is also a hosted facility booking platform (SaaS) at bookaspace.app. Sign up, create your organization and start on the free plan. We run the servers, so there is nothing to install.',
  },
  {
    label: 'What kinds of facilities can I manage?',
    content: 'Anything that is booked by the hour: meeting rooms, classrooms, sports courts, halls, labs, studios, workshops and more. Facilities are grouped by type, and you can customize time slot durations and intervals.',
  },
  {
    label: 'How does Book A Space prevent double bookings?',
    content: 'Every booking is checked against the bookings already made for that facility before it goes through. When several slots are booked together, they are made all at once or not at all, so nobody is left with half a plan.',
  },
  {
    label: 'How do people join my organization?',
    content: 'Share an invite link. You can allow immediate joins or require administrator approval, and admins can also add members directly by phone number.',
  },
  {
    label: 'Does it work on my phone?',
    content: 'Yes. Book A Space runs in the browser on any phone, tablet or computer, with nothing to install, and it was designed for booking from a phone first.',
  },
  {
    label: 'Does it handle time zones?',
    content: 'Yes. Every booking follows your organization\'s time zone, so a 9:00 slot means 9:00 where your facilities are, wherever people book from.',
  },
  {
    label: 'Can I get my data out?',
    content: 'Yes. Admins can export organization data at any time, and members can download their own personal account information.',
  },
]

// Shown by search engines as the page's title, without the name added after it (see app.vue), as it has it already
useSeoMeta({
  title: site.title,
  robots: 'index, follow, max-image-preview:large, max-snippet:-1, max-video-preview:-1',
})

// What the page is about, for search engines: https://schema.org, and https://developers.google.com/search/docs/appearance/structured-data
const home = `${siteUrl}/`
useHead({
  script: [{
    type: 'application/ld+json',
    innerHTML: JSON.stringify({
      '@context': 'https://schema.org',
      '@graph': [
        {
          '@type': 'Organization',
          '@id': `${home}#organization`,
          'name': site.name,
          'url': home,
          'logo': { '@type': 'ImageObject', 'url': `${siteUrl}/icon-512.png`, 'width': 512, 'height': 512 },
          'sameAs': [site.githubOrganization],
        },
        {
          '@type': 'WebSite',
          '@id': `${home}#website`,
          'name': site.name,
          'url': home,
          'description': site.description,
          'inLanguage': 'en',
          'publisher': { '@id': `${home}#organization` },
        },
        {
          '@type': 'WebPage',
          '@id': `${home}#webpage`,
          'name': site.title,
          'url': home,
          'description': site.description,
          'inLanguage': 'en',
          'isPartOf': { '@id': `${home}#website` },
          'about': { '@id': `${home}#app` },
          'primaryImageOfPage': { '@type': 'ImageObject', 'url': `${siteUrl}/og-image.png`, 'width': 1200, 'height': 630 },
        },
        {
          '@type': 'WebApplication',
          '@id': `${home}#app`,
          'name': site.name,
          'url': home,
          'description': site.description,
          'applicationCategory': 'BusinessApplication',
          'applicationSubCategory': 'Facility booking',
          'operatingSystem': 'Any (web browser)',
          'browserRequirements': 'Requires JavaScript and a modern web browser',
          'image': `${siteUrl}/og-image.png`,
          'featureList': [...features, ...adminTools].map(feature => feature.title),
          'isAccessibleForFree': true,
          // The hosted version's free plan
          'offers': { '@type': 'Offer', 'name': 'Free plan', 'price': '0', 'priceCurrency': 'USD', 'url': home },
          'publisher': { '@id': `${home}#organization` },
        },
        {
          '@type': 'SoftwareSourceCode',
          '@id': `${home}#source`,
          'name': site.name,
          'description': 'The source code of Book A Space, an open source facility booking system that can be self-hosted.',
          'codeRepository': site.repository,
          'programmingLanguage': ['Kotlin', 'TypeScript'],
          'targetProduct': { '@id': `${home}#app` },
          'publisher': { '@id': `${home}#organization` },
        },
        {
          '@type': 'FAQPage',
          '@id': `${home}#faq`,
          'isPartOf': { '@id': `${home}#webpage` },
          'mainEntity': faqs.map(faq => ({
            '@type': 'Question',
            'name': faq.label,
            'acceptedAnswer': { '@type': 'Answer', 'text': faq.content },
          })),
        },
      ],
    }),
  }],
})
</script>

<template>
  <div>
    <!-- Somebody who is signed in is taken to where they belong -->
    <ClientOnly v-if="accounts">
      <HomeRedirect />
    </ClientOnly>

    <HomeHero />

    <section
      id="features"
      aria-labelledby="features-title"
      class="scroll-mt-(--header-height)"
    >
      <div class="page-width py-12 lg:py-16">
        <div class="grid gap-x-12 gap-y-3 lg:grid-cols-[7fr_5fr] lg:items-end">
          <h2
            id="features-title"
            class="type-display text-3xl lg:text-[2.375rem]"
          >
            A room booking system everybody can use
          </h2>
          <p class="text-pretty text-muted-foreground lg:text-lg">
            Move bookings out of spreadsheets, group chats and paper sign-up sheets, and onto one calendar that everybody can check.
          </p>
        </div>

        <ul class="mt-8 grid gap-x-10 gap-y-7 sm:grid-cols-2 lg:mt-9 lg:grid-cols-3">
          <li
            v-for="feature in features"
            :key="feature.title"
          >
            <h3 class="type-title flex items-center gap-2.5 text-lg">
              <Icon
                :name="feature.icon"
                class="size-5 shrink-0"
              />
              {{ feature.title }}
            </h3>
            <p class="mt-1.5 text-pretty text-muted-foreground">
              {{ feature.description }}
            </p>
          </li>
        </ul>
      </div>
    </section>

    <section
      id="how-it-works"
      aria-labelledby="how-it-works-title"
      class="scroll-mt-(--header-height) border-y-2 border-ink bg-card"
    >
      <div class="page-width py-12 lg:py-16">
        <div class="grid gap-x-12 gap-y-3 lg:grid-cols-[7fr_5fr] lg:items-end">
          <h2
            id="how-it-works-title"
            class="type-display text-3xl lg:text-[2.375rem]"
          >
            Set up in three steps
          </h2>
          <p class="text-pretty text-muted-foreground lg:text-lg">
            Bring your facilities and your people into one place, and let everybody book what they need.
          </p>
        </div>

        <ol class="mt-8 grid gap-x-10 gap-y-7 lg:mt-9 lg:grid-cols-3">
          <li
            v-for="(step, index) in steps"
            :key="step.title"
            class="flex gap-4 border-t-2 border-ink pt-4"
          >
            <span
              class="type-display w-8 shrink-0 text-4xl"
              aria-hidden="true"
            >{{ index + 1 }}</span>
            <div>
              <h3 class="type-title text-lg">
                {{ step.title }}
              </h3>
              <p class="mt-1.5 text-pretty text-muted-foreground">
                {{ step.description }}
              </p>
            </div>
          </li>
        </ol>
      </div>
    </section>

    <section aria-labelledby="admins-title">
      <div class="page-width py-12 lg:py-16">
        <div class="grid gap-x-12 gap-y-3 lg:grid-cols-[7fr_5fr] lg:items-end">
          <h2
            id="admins-title"
            class="type-display text-3xl lg:text-[2.375rem]"
          >
            Decide who can book what
          </h2>
          <p class="text-pretty text-muted-foreground lg:text-lg">
            Set up teams and facilities, choose who can book each one, and let Book A Space keep the record.
          </p>
        </div>

        <div class="mt-8 grid gap-x-12 gap-y-8 lg:mt-9 lg:grid-cols-[5fr_7fr]">
          <HomePeople class="self-start" />

          <ul class="grid content-between gap-y-5">
            <li
              v-for="tool in adminTools"
              :key="tool.title"
              class="grid gap-x-6 gap-y-0.5 sm:grid-cols-[13rem_1fr] sm:items-baseline"
            >
              <h3 class="type-title">
                {{ tool.title }}
              </h3>
              <p class="text-pretty text-muted-foreground">
                {{ tool.description }}
              </p>
            </li>
          </ul>
        </div>
      </div>
    </section>

    <section
      id="use-cases"
      aria-labelledby="use-cases-title"
      class="scroll-mt-(--header-height) border-y-2 border-ink bg-card"
    >
      <div class="page-width py-12 lg:py-16">
        <div class="grid gap-x-12 gap-y-3 lg:grid-cols-[7fr_5fr] lg:items-end">
          <h2
            id="use-cases-title"
            class="type-display text-3xl lg:text-[2.375rem]"
          >
            Facility booking for any organization that shares space
          </h2>
          <p class="text-pretty text-muted-foreground lg:text-lg">
            If people in your organization take turns with the same spaces, Book A Space can manage the bookings.
          </p>
        </div>

        <ul class="mt-8 grid gap-x-10 gap-y-7 sm:grid-cols-2 lg:mt-9 lg:grid-cols-3">
          <li
            v-for="useCase in useCases"
            :key="useCase.title"
          >
            <h3 class="type-title flex items-center gap-2.5 text-lg">
              <Icon
                :name="useCase.icon"
                class="size-5 shrink-0"
              />
              {{ useCase.title }}
            </h3>
            <p class="mt-1.5 text-pretty text-muted-foreground">
              {{ useCase.description }}
            </p>
          </li>
        </ul>
      </div>
    </section>

    <section
      id="open-source"
      aria-labelledby="open-source-title"
      class="scroll-mt-(--header-height)"
    >
      <div class="page-width py-12 lg:py-16">
        <div class="grid gap-x-12 gap-y-3 lg:grid-cols-[7fr_5fr] lg:items-end">
          <h2
            id="open-source-title"
            class="type-display text-3xl lg:text-[2.375rem]"
          >
            Host it yourself, or let us host it for free
          </h2>
          <p class="text-pretty text-muted-foreground lg:text-lg">
            Book A Space is open source, and the hosted version runs the same code.
          </p>
        </div>

        <!-- One sheet with both on it, as they are the same thing -->
        <ul class="mt-8 grid border-2 border-ink bg-card lg:mt-9 lg:grid-cols-2">
          <li
            v-for="(option, index) in hosting"
            :key="option.title"
            class="flex flex-col items-start p-5 sm:p-7"
            :class="index === 0 && 'border-ink max-lg:border-b-2 lg:border-r-2'"
          >
            <h3 class="type-title flex flex-wrap items-center gap-x-3 gap-y-1 text-xl">
              {{ option.title }}
              <Badge :variant="index === 0 ? 'secondary' : 'outline'">
                {{ option.badge }}
              </Badge>
            </h3>
            <p class="mt-3 max-w-lg text-pretty">
              {{ option.description }}
            </p>
            <ul class="mt-4 mb-6 space-y-2">
              <li
                v-for="point in option.points"
                :key="point"
                class="flex gap-3"
              >
                <Icon
                  name="lucide:check"
                  class="mt-1 size-4 shrink-0"
                />
                {{ point }}
              </li>
            </ul>
            <HomeLinkButton
              :link="index === 0 ? primary[0]! : github"
              class="mt-auto"
            />
          </li>
        </ul>
      </div>
    </section>

    <section
      id="faq"
      aria-labelledby="faq-title"
      class="scroll-mt-(--header-height) border-t-2 border-ink bg-card"
    >
      <div class="page-width py-12 lg:py-16">
        <div class="grid gap-x-12 gap-y-3 lg:grid-cols-[7fr_5fr] lg:items-end">
          <h2
            id="faq-title"
            class="type-display text-3xl lg:text-[2.375rem]"
          >
            Frequently asked questions
          </h2>
          <p class="text-pretty text-muted-foreground lg:text-lg">
            Common questions about setting up and using Book A Space.
          </p>
        </div>

        <!-- Answers that are closed are still in the page, for search engines. Side by side, they open without moving the others. -->
        <Accordion
          type="multiple"
          :unmount-on-hide="false"
          class="mt-6 grid gap-x-12 lg:mt-8 lg:grid-cols-2"
        >
          <div
            v-for="(half, column) in [faqs.slice(0, 6), faqs.slice(6)]"
            :key="column"
            :class="column ? 'lg:border-t-2 lg:border-ink' : 'border-t-2 border-ink'"
          >
            <AccordionItem
              v-for="faq in half"
              :key="faq.label"
              :value="faq.label"
              class="border-b border-border"
            >
              <AccordionTrigger class="py-3 text-base font-semibold hover:underline hover:decoration-primary hover:decoration-2 hover:underline-offset-4">
                {{ faq.label }}
              </AccordionTrigger>
              <AccordionContent class="max-w-prose text-base text-pretty text-muted-foreground">
                {{ faq.content }}
              </AccordionContent>
            </AccordionItem>
          </div>
        </Accordion>
      </div>
    </section>

    <section
      aria-labelledby="closing-title"
      class="border-t-2 border-ink bg-primary text-primary-foreground [--ring:var(--primary-foreground)]"
    >
      <div class="page-width flex flex-col gap-6 py-10 lg:flex-row lg:items-center lg:justify-between lg:py-12">
        <div>
          <h2
            id="closing-title"
            class="type-display text-3xl lg:text-[2.375rem]"
          >
            Ready to stop double booking?
          </h2>
          <p class="mt-3 max-w-xl text-pretty lg:text-lg">
            Start on the free hosted plan, or get the code from GitHub and run it yourself.
          </p>
        </div>
        <!-- Neither is orange, on orange -->
        <div class="flex shrink-0 flex-wrap items-center gap-x-5 gap-y-4 pe-2">
          <HomeLinkButton
            v-for="link in [primary[0]!, github]"
            :key="link.label"
            :link="{ ...link, variant: 'outline' }"
            size="lg"
          />
        </div>
      </div>
    </section>
  </div>
</template>
