<script setup lang="ts">
// For somebody new to booking: where to learn how, before they go and try. It goes once they have been through the walkthrough of the
// booking page, or have picked a time there, or say they don't want it. Admins have the setup checklist in its place.
const { path } = useTenant()
const { toured, picked } = useBookingHelpMemory()
const hidden = useLocalStorage('bookaspace:welcome-hidden', false)
const shown = computed(() => !hidden.value && !toured.value && !picked.value)

function hide() {
  hidden.value = true
}
</script>

<template>
  <section
    v-if="shown"
    aria-label="New here?"
    data-testid="welcome"
    class="bleed -mb-4 flex flex-wrap items-center gap-x-8 gap-y-4 border-b-2 border-ink bg-muted px-(--gutter) py-4"
  >
    <div class="min-w-64 flex-1">
      <h2 class="type-title text-lg">
        New here?
      </h2>
      <p class="mt-1 max-w-prose text-sm text-muted-foreground">
        To book a facility, drag across a free time on the calendar. The tour shows you how.
      </p>
    </div>
    <div class="flex flex-wrap items-center gap-3">
      <Button
        variant="outline"
        as-child
      >
        <NuxtLink :to="{ path: path('book'), state: { tour: true } }">
          <Icon name="lucide:route" />
          Take the tour
        </NuxtLink>
      </Button>
      <Button
        variant="secondary"
        as-child
      >
        <NuxtLink :to="path('guide')">
          <Icon name="lucide:book-open" />
          How to book
        </NuxtLink>
      </Button>
      <Button
        variant="ghost"
        @click="hide"
      >
        Dismiss
      </Button>
    </div>
  </section>
</template>
