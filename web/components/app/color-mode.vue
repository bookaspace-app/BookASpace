<script setup lang="ts">
// Light or dark. Which it is isn't known until the page is in the browser, so until then there is only the room it takes.
const colorMode = useColorMode()
const dark = computed(() => colorMode.value === 'dark')

function toggle() {
  colorMode.preference = dark.value ? 'light' : 'dark'
}
</script>

<template>
  <ClientOnly>
    <Button
      variant="ghost"
      size="icon"
      :aria-label="dark ? 'Switch to light mode' : 'Switch to dark mode'"
      @click="toggle"
    >
      <Icon :name="dark ? 'lucide:sun' : 'lucide:moon'" />
    </Button>
    <template #fallback>
      <span class="size-10" />
    </template>
  </ClientOnly>
</template>
