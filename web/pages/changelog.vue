<script setup lang="ts">
definePageMeta({
  layout: 'app',
})

const { data: home } = await useAsyncData(() => queryCollection('content').path('/changelog').first())

useSeoMeta({
  title: home.value?.title,
  description: home.value?.description,
})
</script>

<template>
  <AppPage title="What's new">
    <article class="prose w-full">
      <ContentRenderer
        v-if="home"
        :value="home"
      />
    </article>
  </AppPage>
</template>
