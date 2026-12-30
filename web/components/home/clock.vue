<script setup lang="ts">
import { DAY, clock } from '~/lib/home-building'

// The day as a ruler, with the time as a tab that slides along it. It is a range input underneath, which is what is dragged, focused and
// read out: the tab is drawn over the input's own, which is as wide.
const hour = defineModel<number>({ required: true })

defineProps<{
  /** What there is to say about the hour it is at, for those who can't see what changes with it */
  valueText: string
}>()

const length = DAY.to - DAY.from
const hours = Array.from({ length: length + 1 }, (_, i) => DAY.from + i)
const along = (at: number) => `${((at - DAY.from) / length) * 100}%`
</script>

<template>
  <div class="clock relative h-16">
    <div class="absolute inset-x-(--tab-half) inset-y-0">
      <!-- What has been, shaded as it is on the timeline -->
      <div
        class="hatched absolute top-0 left-0 h-6"
        :style="{ width: along(hour) }"
      />
      <div class="absolute inset-x-0 top-6 h-0.5 bg-ink" />

      <div
        v-for="(at, i) in hours"
        :key="at"
        class="absolute top-6 h-3 w-0.5 -translate-x-1/2 bg-ink"
        :style="{ left: along(at) }"
        aria-hidden="true"
      >
        <span
          class="absolute top-4 left-1/2 -translate-x-1/2 text-xs text-muted-foreground tabular-nums"
          :class="[i % 2 && 'max-sm:hidden', Math.abs(at - hour) < 0.7 && 'invisible']"
        >{{ at }}</span>
      </div>
    </div>

    <input
      v-model.number="hour"
      type="range"
      :min="DAY.from"
      :max="DAY.to"
      step="0.25"
      aria-label="Time of day"
      :aria-valuetext="valueText"
      class="peer absolute inset-x-0 top-0 z-10 h-12 w-full cursor-ew-resize touch-pan-y opacity-0"
    >
    <div
      class="solid absolute top-1.5 flex h-9 w-(--tab) -translate-x-1/2 items-center justify-center bg-card font-bold tabular-nums peer-hover:bg-accent peer-focus-visible:outline-2 peer-focus-visible:outline-offset-2 peer-focus-visible:outline-ring"
      :style="{ left: `calc(var(--tab-half) + (100% - var(--tab)) * ${(hour - DAY.from) / length})` }"
      aria-hidden="true"
    >
      {{ clock(hour) }}
    </div>
  </div>
</template>

<style scoped>
.clock {
  --tab: 4.5rem;
  --tab-half: calc(var(--tab) / 2);
}

/* The input's own tab is where the drawn one is, and is what the mouse takes hold of */
input::-webkit-slider-thumb {
  width: 4.5rem;
  height: 3rem;
}

input::-moz-range-thumb {
  width: 4.5rem;
  height: 3rem;
}
</style>
