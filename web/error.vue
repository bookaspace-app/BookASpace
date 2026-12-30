<script setup lang="ts">
import type { NuxtError } from '#app'

// What is shown in place of everything when an address leads nowhere, or a page can't be drawn
const props = defineProps<{ error: NuxtError }>()

const missing = computed(() => props.error.statusCode === 404)
useHead({ title: () => missing.value ? 'Page not found | Book A Space' : 'Something went wrong | Book A Space' })
</script>

<template>
  <div class="flex min-h-svh flex-col">
    <header class="border-b-2 border-ink bg-card">
      <div class="page-width flex h-(--header-height) items-center">
        <AppLogo />
      </div>
    </header>
    <main class="page-width flex flex-1 items-center justify-center py-10">
      <AppNotice
        :icon="missing ? 'lucide:map-pin-off' : 'lucide:circle-alert'"
        :title="missing ? 'Page not found' : 'Something went wrong'"
        :description="missing ? 'Nothing is at this address. Check it for typos, or start from the home page.' : 'The page couldn\'t be shown. Try again from the home page.'"
      >
        <Button @click="clearError({ redirect: '/' })">
          Go to the home page
        </Button>
      </AppNotice>
    </main>
  </div>
</template>
