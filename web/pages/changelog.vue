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
  <AppPage title="Changelog">
    <article class="prose mx-auto w-full py-2">
      <ContentRenderer
        v-if="home"
        :value="home"
      />
    </article>
  </AppPage>
</template>
