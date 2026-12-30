<script setup lang="ts">
import type { HTMLAttributes } from 'vue'
import type { AlertVariants } from '.'
import { cn } from 'cn'
import { alertVariants } from '.'

// Only what has gone wrong interrupts a screen reader
const props = defineProps<{
  class?: HTMLAttributes['class']
  variant?: AlertVariants['variant']
}>()
</script>

<template>
  <div
    data-slot="alert"
    :class="cn(alertVariants({ variant }), props.class)"
    :role="variant === 'destructive' ? 'alert' : undefined"
  >
    <slot />
  </div>
</template>
