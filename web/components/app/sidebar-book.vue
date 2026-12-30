<script setup lang="ts">
import { useSidebar } from '~/components/ui/sidebar'

// What the app is for, at the top of the menu on every page. The menu can be shut, so it is an icon then.
defineProps<{
  to: string
  active?: boolean
}>()

const { setOpenMobile } = useSidebar()
</script>

<template>
  <div class="px-3 pt-4 pb-2 group-data-[collapsible=icon]:px-1">
    <Button
      as-child
      class="w-full justify-start aria-[current=page]:border-ink group-data-[collapsible=icon]:justify-center group-data-[collapsible=icon]:px-0 [--rest:3px]"
    >
      <NuxtLink
        :to="to"
        :aria-current="active ? 'page' : undefined"
        @click="setOpenMobile(false)"
      >
        <Icon name="lucide:calendar-plus" />
        <span class="group-data-[collapsible=icon]:sr-only">Book a space</span>
      </NuxtLink>
    </Button>
  </div>
</template>
