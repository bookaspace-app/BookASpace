<script setup lang="ts">
import type { HomeLink } from '~/composables/home'
import type { Assistant } from '~/lib/ai-assistants'
import { assistantsFor, stepsAsText } from '~/lib/ai-assistants'
import { site } from '~/lib/site'

definePageMeta({
  layout: 'marketing',
})

// This page is drawn when the app is built (see routeRules in nuxt.config.ts), so everything here is in its HTML for search engines
// and link previews. What depends on who is signed in is in useHomeLinks, and the way out for somebody signed in is only drawn in the browser.
const accounts = usesAccounts()
const { primary } = useHomeLinks()
const { siteUrl, mcpUrl } = useRuntimeConfig().public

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
    description: 'See every facility on one timeline, grouped by type, for 1 to 30 days at a time. Free times stand out, so nobody has to ask around.',
    icon: 'lucide:calendar-range',
  },
  {
    title: 'Drag to book',
    description: 'Drag across a free time on the calendar, add the details and confirm. A guided tour shows new members how.',
    icon: 'lucide:mouse-pointer-click',
  },
  {
    title: 'No double bookings',
    description: 'Every booking is checked against existing ones, so a facility cannot be booked twice for the same time.',
    icon: 'lucide:shield-check',
  },
  {
    title: 'Book several at once',
    description: 'Choose several facilities and days, then book them together. If one conflicts with an existing booking, none are booked until you resolve it.',
    icon: 'lucide:layers',
  },
  {
    title: 'Telegram notifications',
    description: 'Receive a Telegram message when a booking is made, changed or cancelled, for your team or the whole organization.',
    icon: 'simple-icons:telegram',
  },
  {
    title: 'Google Calendar sync',
    description: 'Bookings appear in your organization\'s Google Calendar and update there when they change.',
    icon: 'lucide:calendar-sync',
  },
]

// The two ways to have it, which is the same code either way
const hosting = [
  {
    title: 'Hosted for you',
    badge: 'Free forever',
    description: 'Create your organization at bookaspace.app. We run the servers.',
    points: [
      'A free plan that never expires',
      'No installation or updates',
    ],
  },
  {
    title: 'On your own servers',
    badge: 'Open source',
    description: 'The code for the API and the web app is on GitHub. Run it on your own infrastructure, keep your data there, and change the code to suit you.',
    points: [
      'A Dockerfile for the API, with data stored in TiDB',
      'Your own limits on facilities, members and bookings',
      'Setup and deployment instructions in the README',
    ],
  },
]

const steps = [
  {
    title: 'Create your organization',
    description: 'Choose a name, a web address and a time zone. You become the first admin.',
  },
  {
    title: 'Add facilities and people',
    description: 'List the spaces people can book, set up your teams, and share an invite link.',
  },
  {
    title: 'Start booking',
    description: 'Members see what is free and book it from a phone, tablet or computer.',
  },
]

const adminTools = [
  {
    title: 'Teams and roles',
    description: 'Group members into teams. Admins manage the facilities, members and settings.',
  },
  {
    title: 'Invite links with approval',
    description: 'Anyone with the link can join, either immediately or after an admin approves them.',
  },
  {
    title: 'Change history',
    description: 'See who changed a setting, facility, team or member, and when.',
  },
  {
    title: 'Data export',
    description: 'Download your organization\'s members, bookings and history as a JSON file at any time.',
  },
  {
    title: 'One time zone',
    description: 'Every booking uses the organization\'s time zone, even when it is made from another one.',
  },
]

const useCases = [
  {
    title: 'Schools and universities',
    icon: 'lucide:school',
    description: 'Classrooms, labs, lecture theatres and halls shared by departments, clubs and student groups.',
  },
  {
    title: 'Sports clubs and leisure',
    icon: 'lucide:volleyball',
    description: 'Courts, pitches, pools and gyms booked by teams and individual members.',
  },
  {
    title: 'Offices and coworking',
    icon: 'lucide:presentation',
    description: 'Meeting rooms, focus booths and event spaces for teams that share a building.',
  },
  {
    title: 'Teams and associations',
    icon: 'lucide:wrench',
    description: 'Workshops, training rooms and meeting spaces shared by several teams.',
  },
  {
    title: 'Communities and residences',
    icon: 'lucide:party-popper',
    description: 'Function rooms, multipurpose halls and barbecue pits for residents and community groups.',
  },
  {
    title: 'Churches and non-profits',
    icon: 'lucide:church',
    description: 'Halls, rooms and studios shared by ministries, volunteers and community programmes.',
  },
]

interface Faq extends Partial<Pick<Assistant, 'steps' | 'note'>> {
  label: string
  content?: string
  /** For links to it */
  id?: string
}

// Left out when there is no address to give an assistant (see nuxt.config.ts)
const assistantFaq = 'Can I book from an AI assistant?'
const assistantFaqs: Faq[] = mcpUrl
  ? [
      {
        id: 'faq-ai',
        label: assistantFaq,
        content: `Yes. Book A Space works with assistants that support the Model Context Protocol (MCP), such as Claude and ChatGPT. Add ${mcpUrl} to your assistant and sign in with your Book A Space account. Then ask it what is free, or to make, change or cancel a booking.`,
      },
      ...assistantsFor(mcpUrl).map(({ name, steps, note }) => ({ label: `How do I add Book A Space to ${name}?`, steps, note })),
      {
        label: 'Can I use a different AI assistant?',
        content: `Yes, if it supports remote MCP servers and can sign in with a client ID metadata document. Add ${mcpUrl} as a server that uses HTTP and OAuth. Assistants that need dynamic client registration cannot sign in yet.`,
      },
      {
        label: 'What can an AI assistant do with my account?',
        content: 'It can see your organizations, their facilities and their bookings, and it can make, change and cancel bookings as you. The same rules and limits apply to it as to you. It cannot manage members, teams, facilities or settings. Check what it is about to do before you approve it, because a cancelled booking cannot be restored.',
      },
    ]
  : []

const faqs: Faq[] = [
  {
    label: 'What is Book A Space?',
    content: 'Book A Space is an open source facility booking system for organizations that share spaces. Members see which rooms, courts and halls are free and book them online. Admins decide what can be booked and by whom. You can host it yourself or use the hosted version on its free plan.',
  },
  {
    label: 'Is Book A Space free?',
    content: 'Yes. The hosted version has a free plan that never expires. The code is also free to download and run on your own servers.',
  },
  {
    label: 'Is Book A Space open source?',
    content: 'Yes. The code for the API and the web app is public on GitHub, at github.com/bookaspace-app/BookASpace. You can run it yourself and change it to suit your organization.',
  },
  {
    label: 'Can I self-host Book A Space?',
    content: 'Yes. The API is a Kotlin app with a Dockerfile, the web app is built with Nuxt, and the data is stored in TiDB. You also need a Telegram bot for notifications and a Clerk account for sign-in. The README on GitHub covers setup and deployment. You set your own limits on facilities, members and bookings.',
  },
  {
    label: 'Do I have to host it myself?',
    content: 'No. Book A Space is also a hosted facility booking platform (SaaS) at bookaspace.app. Sign up, create your organization and start on the free plan. We run the servers, so you have nothing to install.',
  },
  {
    label: 'What kinds of facilities can I manage?',
    content: 'Any space that is booked by time, such as meeting rooms, classrooms, sports courts, halls, labs, studios and workshops. You can group facilities by type and set the shortest booking to 15 minutes, 30 minutes or 1 hour.',
  },
  {
    label: 'How does Book A Space prevent double bookings?',
    content: 'Before a booking is made, it is checked against the existing bookings for that facility. When you book several slots together, they are made all at once or not at all.',
  },
  {
    label: 'How do people join my organization?',
    content: 'Share an invite link. People can join immediately, or you can require an admin to approve them first. Admins can also add members by phone number.',
  },
  {
    label: 'Does it work on my phone?',
    content: 'Yes. Book A Space runs in the browser on phones, tablets and computers, so you have nothing to install.',
  },
  {
    label: 'Does it handle time zones?',
    content: 'Yes. Every booking uses your organization\'s time zone, so 9:00 means 9:00 where your facilities are.',
  },
  {
    label: 'Can I get my data out?',
    content: 'Yes. Admins can export the organization\'s data at any time, and members can download their own.',
  },
  ...assistantFaqs,
]
const faqsPerColumn = Math.ceil(faqs.length / 2)

// Those that are open
const openFaqs = ref<string[]>([])
function openAssistantFaq() {
  if (!openFaqs.value.includes(assistantFaq)) {
    openFaqs.value = [...openFaqs.value, assistantFaq]
  }
}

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
          'featureList': [...[...features, ...adminTools].map(feature => feature.title), ...(mcpUrl ? ['Booking from AI assistants (MCP)'] : [])],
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
            'acceptedAnswer': { '@type': 'Answer', 'text': faq.content ?? stepsAsText({ steps: faq.steps ?? [], note: faq.note }) },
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
            Replace spreadsheets, group chats and paper sign-up sheets with one calendar that everybody can see.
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

        <HomeAssistant
          v-if="mcpUrl"
          class="mt-10 lg:mt-12"
          @connect="openAssistantFaq"
        />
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
            Create an organization, add your facilities and members, and start taking bookings.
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
            Open a facility to everyone, or limit it to the teams you choose.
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
            Use it wherever people take turns with the same rooms, courts or labs.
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
            Both options run the same open source code.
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
            Pricing, hosting, setup{{ mcpUrl ? ', AI assistants' : '' }} and everyday use.
          </p>
        </div>

        <!-- Answers that are closed are still in the page, for search engines. Side by side, they open without moving the others. -->
        <Accordion
          v-model="openFaqs"
          type="multiple"
          :unmount-on-hide="false"
          class="mt-6 grid gap-x-12 lg:mt-8 lg:grid-cols-2"
        >
          <div
            v-for="(half, column) in [faqs.slice(0, faqsPerColumn), faqs.slice(faqsPerColumn)]"
            :key="column"
            :class="column ? 'lg:border-t-2 lg:border-ink' : 'border-t-2 border-ink'"
          >
            <AccordionItem
              v-for="faq in half"
              :id="faq.id"
              :key="faq.label"
              :value="faq.label"
              class="scroll-mt-(--header-height) border-b border-border"
            >
              <AccordionTrigger class="py-3 text-base font-semibold hover:underline hover:decoration-primary hover:decoration-2 hover:underline-offset-4">
                {{ faq.label }}
              </AccordionTrigger>
              <AccordionContent class="max-w-prose text-base text-pretty text-muted-foreground">
                <AssistantSteps
                  v-if="faq.steps"
                  :steps="faq.steps"
                  :note="faq.note"
                />
                <template v-else>
                  {{ faq.content }}
                </template>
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
            Start on the free hosted plan, or run the code on your own servers.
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
