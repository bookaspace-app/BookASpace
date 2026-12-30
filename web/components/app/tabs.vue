<script setup lang="ts">
export interface PageTab {
  label: string
  to: string
}

// The pages of one part of the app, in the bar along the top in place of a title: the one that is open is the title. They are links, so
// each has an address, and opens in a tab of its own.
defineProps<{
  tabs: PageTab[]
  /** How many of what the open one lists there are */
  count?: number
}>()

const route = useRoute()
</script>

<template>
  <ul class="flex min-w-0 items-stretch gap-4 self-stretch overflow-x-auto overflow-y-hidden px-1 [scrollbar-width:none] sm:gap-6">
    <li
      v-for="tab in tabs"
      :key="tab.to"
      class="flex"
    >
      <component
        :is="route.path === tab.to ? 'h1' : 'div'"
        class="flex items-center gap-2 border-y-4 border-transparent"
        :class="route.path === tab.to && 'border-b-primary'"
      >
        <NuxtLink
          :to="tab.to"
          class="type-title text-base whitespace-nowrap sm:text-lg"
          :class="route.path !== tab.to && 'text-muted-foreground hover:text-foreground'"
          :aria-current="route.path === tab.to ? 'page' : undefined"
        >{{ tab.label }}</NuxtLink>
        <Badge
          v-if="count !== undefined && route.path === tab.to"
          variant="secondary"
          class="max-sm:hidden"
        >
          {{ count }}
        </Badge>
      </component>
    </li>
  </ul>
</template>
