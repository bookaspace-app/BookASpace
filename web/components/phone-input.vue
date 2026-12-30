<script setup lang="ts">
// A local phone number, after the country code that all of them have
const model = defineModel<string>({ required: true })

defineOptions({ inheritAttrs: false })
</script>

<template>
  <div class="relative">
    <span class="pointer-events-none absolute inset-y-0 left-0 flex w-12 items-center justify-center border-e-2 border-ink text-sm tabular-nums">+65</span>
    <Input
      v-bind="$attrs"
      v-model="model"
      type="tel"
      inputmode="numeric"
      class="pl-15 tabular-nums"
    />
  </div>
</template>
