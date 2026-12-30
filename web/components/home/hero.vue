<script setup lang="ts">
import { site } from '~/lib/site'
import { DAY } from '~/lib/home-building'

// The top of the home page: what it is, and a day in a building that uses it. The schedule is what the app shows and the building is what
// it means, at the moment that the line on the schedule is dragged to.
const { primary } = useHomeLinks()

const hour = ref(DAY.now)
const pointed = ref<string>()
</script>

<template>
  <!-- What is taken now is one colour on both -->
  <section class="overflow-x-clip border-b-2 border-ink [--taken:color-mix(in_oklab,var(--secondary),var(--ink)_18%)] dark:[--taken:color-mix(in_oklab,var(--secondary),var(--ink)_38%)]">
    <div class="page-width pt-6 pb-8 sm:pt-8 lg:pt-4 lg:pb-7">
      <div class="grid items-center gap-x-6 lg:grid-cols-[5fr_7fr]">
        <div class="z-10">
          <h1 class="type-display text-[clamp(1.75rem,9.3vw,3.25rem)] lg:text-[min(4vw,3.25rem)]">
            The open source facility booking system
          </h1>
          <p class="mt-4 max-w-lg text-base text-pretty sm:text-lg lg:text-base xl:text-lg">
            Book A Space lets members of your organization see which rooms, courts, halls and labs are free, and book them online. Host it yourself, or use our hosted version on a free plan that never expires.
          </p>
          <div class="mt-5 flex flex-wrap items-center gap-x-5 gap-y-3 lg:mt-6">
            <HomeLinkButton
              v-for="link in primary"
              :key="link.label"
              :link
              size="lg"
            />
            <Button
              variant="link"
              as-child
            >
              <a
                :href="site.repository"
                target="_blank"
                rel="noopener"
              >View the code on GitHub</a>
            </Button>
          </div>
        </div>

        <HomeBuilding
          v-model:pointed="pointed"
          :hour
          class="mx-auto mt-5 w-full max-w-2xl lg:mt-0 lg:max-w-[min(100%,82svh)]"
        />
      </div>

      <HomeSchedule
        v-model="hour"
        v-model:pointed="pointed"
        class="mt-4 lg:mt-3"
      />
    </div>
  </section>
</template>
