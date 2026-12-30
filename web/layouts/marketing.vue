<script setup lang="ts">
import { site } from '~/lib/site'

// The home page's: a header with the way round the page, and a footer. Drawn when the app is built (see routeRules in nuxt.config.ts),
// so what depends on who is signed in comes from useHomeLinks, and the banner is only drawn in the browser.
const { primary, header } = useHomeLinks()

const sections = [
  { label: 'Features', to: '/#features' },
  { label: 'How it works', to: '/#how-it-works' },
  { label: 'Use cases', to: '/#use-cases' },
  { label: 'Open source', to: '/#open-source' },
  { label: 'FAQ', to: '/#faq' },
]

const year = new Date().getFullYear()

// The menu where the header is too narrow for the sections. Following a link in it closes it.
const menuOpen = ref(false)
let followed = false
function follow() {
  followed = true
  menuOpen.value = false
}
// The focus goes to the section then (plugins/focus.client.ts), rather than back to the menu's button
function onMenuClosed(event: Event) {
  if (followed) {
    event.preventDefault()
    followed = false
  }
}

// Going to a section glides there, unless somebody would rather it didn't
useHead({ htmlAttrs: { class: 'motion-safe:scroll-smooth' } })
</script>

<template>
  <div class="flex min-h-svh flex-col">
    <header class="sticky top-0 z-40 border-b-2 border-ink bg-card">
      <div class="page-width flex h-(--header-height) items-center gap-1 sm:gap-2">
        <AppLogo />

        <nav
          aria-label="Sections"
          class="mx-auto max-lg:hidden"
        >
          <ul class="flex items-center">
            <li
              v-for="section in sections"
              :key="section.to"
            >
              <Button
                variant="ghost"
                as-child
              >
                <NuxtLink :to="section.to">{{ section.label }}</NuxtLink>
              </Button>
            </li>
          </ul>
        </nav>

        <div class="flex items-center gap-1 max-lg:ms-auto">
          <Button
            variant="ghost"
            size="icon"
            as-child
          >
            <a
              :href="site.repository"
              target="_blank"
              rel="noopener"
              aria-label="Book A Space on GitHub"
            >
              <Icon name="simple-icons:github" />
            </a>
          </Button>
          <AppColorMode />

          <HomeLinkButton
            v-for="link in header"
            :key="link.label"
            :link
            class="ms-1 max-sm:hidden"
          />

          <Sheet v-model:open="menuOpen">
            <SheetTrigger as-child>
              <Button
                variant="ghost"
                size="icon"
                aria-label="Open menu"
                class="lg:hidden"
              >
                <Icon name="lucide:menu" />
              </Button>
            </SheetTrigger>
            <SheetContent @close-auto-focus="onMenuClosed">
              <SheetHeader class="h-(--header-height) justify-center border-b-2 border-ink py-0">
                <SheetTitle>Menu</SheetTitle>
                <SheetDescription class="sr-only">
                  The sections of this page, and the way in
                </SheetDescription>
              </SheetHeader>

              <nav
                aria-label="Sections"
                class="-mt-4"
              >
                <ul class="divide-y divide-border border-b-2 border-ink">
                  <li
                    v-for="section in sections"
                    :key="section.to"
                  >
                    <NuxtLink
                      :to="section.to"
                      class="type-title block px-4 py-3.5 text-lg -outline-offset-2 hover:bg-accent"
                      @click="follow"
                    >
                      {{ section.label }}
                    </NuxtLink>
                  </li>
                </ul>
              </nav>

              <div class="flex flex-col gap-4 px-4 pe-6">
                <HomeLinkButton
                  v-for="link in primary"
                  :key="link.label"
                  :link
                  size="lg"
                  @click="menuOpen = false"
                />
              </div>
            </SheetContent>
          </Sheet>
        </div>
      </div>
    </header>

    <main class="flex flex-1 flex-col">
      <ClientOnly>
        <div
          v-if="$growthbook.isOn('banner')"
          class="page-width py-4"
        >
          <Alert variant="warning">
            <Icon name="lucide:triangle-alert" />
            <AlertTitle>{{ $growthbook.getFeatureValue('banner', 'This should not be here!') }}</AlertTitle>
          </Alert>
        </div>
      </ClientOnly>

      <slot />
    </main>

    <!-- Laid out like the title block in the corner of a drawing -->
    <footer class="border-t-2 border-ink bg-card">
      <div class="page-width grid sm:grid-cols-2 lg:grid-cols-[2fr_1.6fr_1fr]">
        <div class="border-border py-8 max-sm:border-b sm:max-lg:col-span-2 sm:max-lg:border-b lg:border-r lg:pe-12">
          <AppLogo />
          <p class="mt-4 max-w-sm text-sm text-pretty text-muted-foreground">
            Open source facility booking for organizations that share space. Host it yourself, or use the hosted version on its free plan.
          </p>
        </div>

        <nav
          aria-labelledby="footer-product"
          class="border-border py-8 max-sm:border-b sm:border-r lg:ps-10"
        >
          <h2
            id="footer-product"
            class="type-title text-base"
          >
            Product
          </h2>
          <ul class="mt-3 columns-2 gap-x-8 text-sm">
            <li
              v-for="section in sections"
              :key="section.to"
            >
              <NuxtLink
                :to="section.to"
                class="inline-block py-1.5 decoration-primary decoration-2 underline-offset-4 hover:underline"
              >
                {{ section.label }}
              </NuxtLink>
            </li>
            <li>
              <a
                :href="site.repository"
                target="_blank"
                rel="noopener"
                class="inline-block py-1.5 decoration-primary decoration-2 underline-offset-4 hover:underline"
              >Source code on GitHub</a>
            </li>
          </ul>
        </nav>

        <nav
          aria-labelledby="footer-start"
          class="py-8 sm:ps-10"
        >
          <h2
            id="footer-start"
            class="type-title text-base"
          >
            Get started
          </h2>
          <ul class="mt-3 text-sm">
            <li
              v-for="link in primary"
              :key="link.label"
            >
              <NuxtLink
                :to="link.to"
                class="inline-block py-1.5 decoration-primary decoration-2 underline-offset-4 hover:underline"
              >
                {{ link.label }}
              </NuxtLink>
            </li>
          </ul>
        </nav>
      </div>

      <div class="border-t-2 border-ink">
        <div class="page-width flex min-h-16 flex-wrap items-center justify-between gap-4 py-3 text-sm">
          <p>© {{ year }} Book A Space</p>
          <HomeThemeSelect />
        </div>
      </div>
    </footer>
  </div>
</template>
