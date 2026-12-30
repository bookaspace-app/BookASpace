<script setup lang="ts">
definePageMeta({
  layout: 'app',
})

const { data: home } = await useAsyncData(() => queryCollection('content').path('/help').first())

useSeoMeta({
  title: home.value?.title,
  description: home.value?.description,
})
</script>

<template>
  <AppPage title="FAQs">
    <article class="prose mx-auto w-full py-2">
      <ContentRenderer
        v-if="home"
        :value="home"
      />
    </article>
  </AppPage>
</template>
