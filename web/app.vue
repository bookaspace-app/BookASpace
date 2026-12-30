<script setup lang="ts">
import { site } from '~/lib/site'
import { Toaster } from '~/components/ui/sonner'
import 'vue-sonner/style.css'

const route = useRoute()
const { siteUrl } = useRuntimeConfig().public

// The address a page is known by to search engines and link previews: without the query, which only says what is shown on it
const url = computed(() => `${siteUrl}${route.path}`)

// On a phone the main button of a page is at the bottom, where a toast would cover it
const isPhone = useMediaQuery('(max-width: 640px)')

useHead({
  title: site.name,
  // A page's own title, and then the name, unless it has it already (the home page's)
  titleTemplate: title => !title || title.includes(site.name) ? title || site.name : `${title} | ${site.name}`,
  link: [{ rel: 'canonical', href: url }],
})

useSeoMeta({
  ogUrl: url,
})
</script>

<template>
  <TooltipProvider :delay-duration="300">
    <NuxtRouteAnnouncer />
    <NuxtLoadingIndicator color="var(--primary)" />
    <NuxtLayout>
      <NuxtPage />
    </NuxtLayout>
    <ClientOnly>
      <Toaster :position="isPhone ? 'top-center' : 'bottom-right'" />
    </ClientOnly>
  </TooltipProvider>
</template>
