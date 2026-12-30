<script setup lang="ts">
import type { ButtonVariants } from '~/components/ui/button'
import type { HomeLink } from '~/composables/home'

// One of the links of composables/home.ts, drawn as a button
defineProps<{
  link: HomeLink
  size?: ButtonVariants['size']
}>()
</script>

<template>
  <Button
    as-child
    :variant="link.variant"
    :size
  >
    <NuxtLink
      :to="link.to"
      :target="link.external ? '_blank' : undefined"
    >
      <Icon
        v-if="link.icon"
        :name="link.icon"
      />
      {{ link.label }}
    </NuxtLink>
  </Button>
</template>
