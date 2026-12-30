<script setup lang="ts">
import type { HTMLAttributes } from 'vue'
import { cn } from 'cn'

const props = defineProps<{
  class?: HTMLAttributes['class']
}>()
</script>

<template>
  <div
    data-slot="empty"
    :class="cn(
      'flex min-w-0 flex-col items-center justify-center text-balance hatched border-2 border-dashed border-muted-foreground bg-card p-6 text-center md:p-8',
      props.class,
    )"
  >
    <slot />
  </div>
</template>
