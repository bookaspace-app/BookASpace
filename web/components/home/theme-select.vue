<script setup lang="ts">
// Light, dark, or as the device is, which is what the button in the header can't go back to. What was picked isn't known until the page
// is in the browser, so until then there is only the room it takes.
const colorMode = useColorMode()

const themes = [
  { value: 'system', label: 'System', icon: 'lucide:monitor' },
  { value: 'light', label: 'Light', icon: 'lucide:sun' },
  { value: 'dark', label: 'Dark', icon: 'lucide:moon' },
]
const icon = computed(() => themes.find(theme => theme.value === colorMode.preference)?.icon ?? 'lucide:monitor')
</script>

<template>
  <ClientOnly>
    <Select v-model="colorMode.preference">
      <SelectTrigger
        aria-label="Theme"
        class="w-36"
      >
        <Icon :name="icon" />
        <SelectValue />
      </SelectTrigger>
      <SelectContent>
        <SelectItem
          v-for="theme in themes"
          :key="theme.value"
          :value="theme.value"
        >
          {{ theme.label }}
        </SelectItem>
      </SelectContent>
    </Select>
    <template #fallback>
      <span class="h-10 w-36" />
    </template>
  </ClientOnly>
</template>
