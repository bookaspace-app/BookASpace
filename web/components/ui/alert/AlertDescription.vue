<script setup lang="ts">
import type { HTMLAttributes } from 'vue'
import { cn } from 'cn'

const props = defineProps<{
  class?: HTMLAttributes['class']
}>()
</script>

<template>
  <div
    data-slot="alert-description"
    :class="cn('text-foreground/85 text-sm [&_p]:leading-relaxed', props.class)"
  >
    <slot />
  </div>
</template>
