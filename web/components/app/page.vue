<script setup lang="ts">
// A page inside the app's shell (layouts/tenant.vue and layouts/app.vue): a bar with its title and what can be done on it, and under it
// what the page is about, which scrolls by itself. A page that fills the height, such as the timeline, puts `flex-1 min-h-0` on what does.
defineProps<{
  title?: string
  /** How many of what the page lists there are, beside the title */
  count?: number
}>()
</script>

<template>
  <header class="flex h-(--header-height) shrink-0 items-center gap-2 border-b-2 border-ink bg-card px-3 sm:gap-3 sm:px-5">
    <SidebarTrigger class="-ms-1" />

    <div class="flex min-w-0 flex-1 items-center gap-2.5">
      <slot name="title">
        <h1 class="type-title truncate text-xl">
          {{ title }}
        </h1>
      </slot>
      <Badge
        v-if="count !== undefined"
        variant="secondary"
      >
        {{ count }}
      </Badge>
    </div>

    <!-- Room on the right for the sides of solid buttons -->
    <div
      v-if="$slots.actions"
      class="flex shrink-0 items-center gap-3 pe-1"
    >
      <slot name="actions" />
    </div>
  </header>

  <div class="flex min-h-0 flex-1 flex-col gap-5 overflow-y-auto p-4 sm:p-6">
    <slot />
  </div>
</template>
