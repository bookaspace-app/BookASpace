<script setup lang="ts">
import { site } from '~/lib/site'
import { DAY, clock, rooms, roomsFree } from '~/lib/home-building'

// The top of the home page: what it is, and a day in a building that uses it, which can be moved through by hand
const { primary } = useHomeLinks()

const hour = ref(DAY.now)

const free = computed(() => {
  const names = roomsFree(hour.value).map(room => room.name)
  return names.length === rooms.length ? 'every room' : names.length ? names.join(', ') : 'nothing'
})
</script>

<template>
  <section class="overflow-x-clip border-b-2 border-ink">
    <div class="page-width">
      <div class="grid pt-8 sm:pt-12 lg:pt-10">
        <div class="pointer-events-none z-10 lg:col-start-1 lg:row-start-1">
          <!-- As wide as its first line, "The open source" -->
          <h1 class="type-display max-w-[11em] text-wrap! text-[clamp(1.75rem,9.3vw,4rem)] lg:text-[clamp(3.25rem,5vw,4.5rem)]">
            The open source facility booking system
          </h1>
          <p class="mt-5 max-w-xl text-base text-pretty sm:text-lg lg:max-w-68 lg:text-base xl:max-w-84 xl:text-[1.0625rem]">
            Book A Space is a facility booking platform for organizations that share rooms, courts, halls and labs. Host it on your own servers, or use the hosted version on a free plan that never expires.
          </p>
          <div class="pointer-events-auto mt-6 flex flex-wrap items-center gap-x-5 gap-y-4 lg:max-w-60">
            <HomeLinkButton
              v-for="link in primary"
              :key="link.label"
              :link
              size="lg"
            />
            <!-- On a line of its own beside the building, which comes close there -->
            <div class="lg:w-full">
              <Button
                variant="link"
                as-child
              >
                <a
                  :href="site.repository"
                  target="_blank"
                  rel="noopener"
                >See the code on GitHub</a>
              </Button>
            </div>
          </div>
        </div>

        <HomeBuilding
          :hour
          class="mt-8 w-full lg:col-start-1 lg:row-start-1 lg:mt-6 lg:w-[min(76%,116svh)] xl:w-[min(86%,116svh)] lg:translate-x-[6%] lg:self-end lg:justify-self-end"
        />
      </div>

      <div class="grid gap-x-10 gap-y-1 pt-4 pb-4 lg:pb-2 lg:grid-cols-[22rem_1fr]">
        <div>
          <p class="text-sm text-muted-foreground">
            Slide the time. The taller a booking, the longer it has left.
          </p>
          <!-- Room for two lines, so that nothing moves as the time does -->
          <p class="mt-0.5 min-h-12 font-bold">
            Free at <span class="tabular-nums">{{ clock(hour) }}</span>: {{ free }}
          </p>
        </div>
        <HomeClock
          v-model="hour"
          :value-text="`${clock(hour)}, free: ${free}`"
        />
      </div>
    </div>
  </section>
</template>
