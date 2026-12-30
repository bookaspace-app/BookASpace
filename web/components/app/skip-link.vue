<!-- The first thing the keyboard comes to: past the menu, to what the page is about. The layout has `id="main"` on that. -->
<template>
  <a
    href="#main"
    class="sr-only z-50 border-2 border-ink bg-card px-4 py-2 font-semibold focus:not-sr-only focus:fixed focus:top-3 focus:left-3"
    @click.prevent="focusNext('#main')"
  >Skip to content</a>
</template>
