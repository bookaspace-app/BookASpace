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
  <section class="flex w-full max-w-xl gap-4 sm:gap-5">
    <div class="flex size-12 shrink-0 items-center justify-center bg-secondary text-secondary-foreground sm:size-14">
      <Icon
        :name="icon"
        class="size-6 sm:size-7"
      />
    </div>
    <div class="min-w-0 flex-1 pt-1">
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
