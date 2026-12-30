<script setup lang="ts" generic="T extends string | number">
// A choice between two or three, all on show. Which one is on is in ink, as it is in the menu.
defineProps<{
  options: { label: string, value: T }[]
  /** What the choice is of */
  label: string
}>()

const chosen = defineModel<T>({ required: true })
</script>

<template>
  <div
    role="group"
    :aria-label="label"
    class="flex shrink-0"
  >
    <Button
      v-for="(option, i) in options"
      :key="option.value"
      variant="secondary"
      class="aria-pressed:bg-ink aria-pressed:text-background"
      :class="i && 'border-s-0'"
      :aria-pressed="chosen === option.value"
      @click="chosen = option.value"
    >
      {{ option.label }}
    </Button>
  </div>
</template>
