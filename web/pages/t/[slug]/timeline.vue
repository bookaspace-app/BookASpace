<script setup lang="ts">
// Where the timeline was before it was the page that bookings open on, for bookmarks and links that were shared
definePageMeta({
  redirect: to => ({ path: to.path.replace(/\/timeline\/?$/, ''), query: to.query }),
})
</script>

<template>
  <div />
</template>
