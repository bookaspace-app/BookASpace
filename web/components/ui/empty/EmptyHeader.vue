<script setup lang="ts">
import type { HTMLAttributes } from 'vue'
import { cn } from 'cn'

const props = defineProps<{
  class?: HTMLAttributes['class']
}>()
</script>

<template>
  <div
    data-slot="empty-header"
    :class="cn(
      'flex w-full max-w-sm flex-col items-center gap-2 bg-card p-6 text-center',
      props.class,
    )"
  >
    <slot />
  </div>
</template>
