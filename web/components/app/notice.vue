<script setup lang="ts">
// All that a page has to say, when there is nothing else on it: that it isn't there, or isn't for them, or that they have to wait. What
// they can do about it goes in the slot.
defineProps<{
  /** Such as `lucide:hourglass` */
  icon: string
  title: string
  description: string
}>()
</script>

<template>
  <section class="flex w-full max-w-xl border-2 border-ink bg-card">
    <div class="flex w-14 shrink-0 justify-center border-e-2 border-ink bg-secondary pt-5 sm:w-18">
      <Icon
        :name="icon"
        class="size-6 sm:size-7"
      />
    </div>
    <div class="min-w-0 flex-1 p-5 pb-6">
      <h1 class="type-title text-xl wrap-break-word">
        {{ title }}
      </h1>
      <p class="mt-2 text-sm text-muted-foreground">
        {{ description }}
      </p>
      <div
        v-if="$slots.default"
        class="mt-5 flex flex-wrap gap-3"
      >
        <slot />
      </div>
    </div>
  </section>
</template>
