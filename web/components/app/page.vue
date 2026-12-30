<script setup lang="ts">
import type { PageTab } from './tabs.vue'

// A page inside the app's shell (layouts/tenant.vue and layouts/app.vue): one bar with its title, what narrows it down and what can be done
// on it, and under it what the page is about, which scrolls by itself. That is the one frame there is: what is on the page has none (see `bleed`).
defineProps<{
  title?: string
  /** The pages it is one of, which are in the bar in place of a title */
  tabs?: PageTab[]
  /** How many of what the page lists there are, beside the title */
  count?: number
}>()
</script>

<template>
  <!-- The tools are beside the title where there is room for them, and under it where there isn't -->
  <header class="@container shrink-0 border-b-2 border-ink bg-card px-3 sm:px-4">
    <div class="flex min-h-[calc(var(--header-height)-2px)] flex-wrap items-center gap-x-3 @5xl:flex-nowrap">
      <SidebarTrigger class="-ms-1" />

      <div class="flex h-[calc(var(--header-height)-2px)] min-w-0 flex-1 items-center gap-2.5 @5xl:flex-none">
        <AppTabs
          v-if="tabs"
          :tabs="tabs"
          :count="count"
        />
        <slot
          v-else
          name="title"
        >
          <h1 class="type-title truncate text-lg">
            {{ title }}
          </h1>
        </slot>
        <Badge
          v-if="!tabs && count !== undefined"
          variant="secondary"
        >
          {{ count }}
        </Badge>
      </div>

      <div
        v-if="$slots.tools"
        class="order-last flex w-full flex-wrap items-center gap-2 pt-2 pb-2.5 @5xl:order-none @5xl:ms-4 @5xl:w-auto @5xl:min-w-0 @5xl:flex-1 @5xl:flex-nowrap @5xl:py-0"
      >
        <slot name="tools" />
      </div>
      <span
        v-else
        class="hidden flex-1 @5xl:block"
      />

      <!-- Room on the right for the side of a solid button -->
      <div
        v-if="$slots.actions"
        class="flex shrink-0 items-center gap-3 pe-1"
      >
        <slot name="actions" />
      </div>
    </div>
  </header>

  <div class="flex min-h-0 flex-1 flex-col gap-4 overflow-y-auto bg-card p-(--gutter) [--gutter:--spacing(3)] sm:[--gutter:--spacing(4)]">
    <slot />
  </div>
</template>
