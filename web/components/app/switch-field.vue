<script setup lang="ts">
// A switch with what it switches beside it, both of which can be pressed
defineProps<{
  label: string
  description?: string
  disabled?: boolean
}>()

const model = defineModel<boolean>({ required: true })
const id = useId()
</script>

<template>
  <div class="flex items-start gap-3">
    <Switch
      :id="id"
      v-model="model"
      :disabled="disabled"
      :aria-describedby="description ? `${id}-description` : undefined"
    />
    <div class="min-w-0 pt-0.5">
      <Label
        :for="id"
        class="leading-snug font-semibold"
      >{{ label }}</Label>
      <p
        v-if="description"
        :id="`${id}-description`"
        class="mt-1 text-sm text-muted-foreground"
      >
        {{ description }}
      </p>
    </div>
  </div>
</template>
