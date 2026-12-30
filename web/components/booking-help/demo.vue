<script setup lang="ts">
// A small calendar with a time being dragged out on it, to show how the booking page's is used: two facilities, a booking already on the
// second, and 10:00 to 11:30 dragged out on the first.
const props = defineProps<{
  touch?: boolean
}>()

const hours = ['09:00', '10:00', '11:00', '12:00']
const description = computed(() => props.touch
  ? 'A finger holds on 10:00 in the Hall column, then drags down to 11:30.'
  : 'A pointer presses on 10:00 in the Hall column, and drags down to 11:30.')
</script>

<template>
  <div
    class="demo"
    role="img"
    :aria-label="description"
  >
    <div class="demo__corner" />
    <div class="demo__heading">
      Hall
    </div>
    <div class="demo__heading">
      Gym
    </div>

    <div class="demo__times">
      <span
        v-for="hour in hours"
        :key="hour"
      >{{ hour }}</span>
    </div>
    <div class="demo__column">
      <div class="demo__picked">
        <BookingHelpGesture
          :touch="touch"
          label="10:00 – 11:30"
          once
        />
      </div>
    </div>
    <div class="demo__column">
      <div class="demo__taken">
        Taken
      </div>
    </div>
  </div>
</template>

<style scoped>
.demo {
  --row: 2.5rem;
  display: grid;
  grid-template-columns: 2.75rem 1fr 1fr;
  grid-template-rows: auto calc(var(--row) * 4);
  overflow: hidden;
  border: 2px solid var(--ink);
  background-color: var(--card);
  font-size: 0.75rem;
  user-select: none;
}

.demo__corner,
.demo__heading {
  padding: 0.25rem;
  border-bottom: 2px solid var(--ink);
}

.demo__heading {
  border-inline-start: 1px solid var(--border);
  text-align: center;
  font-weight: 700;
}

.demo__corner + .demo__heading {
  border-inline-start: 2px solid var(--ink);
}

.demo__times {
  display: grid;
  grid-template-rows: repeat(4, var(--row));
  color: var(--muted-foreground);
  font-size: 0.6875rem;
  font-variant-numeric: tabular-nums;
}

.demo__times span {
  padding-inline: 0.25rem;
  text-align: end;
  transform: translateY(-0.6em);
}

.demo__times span:first-child {
  transform: none;
}

/* An hour a row, ruled */
.demo__column {
  position: relative;
  border-inline-start: 1px solid var(--border);
  background-image: linear-gradient(to bottom, var(--border) 1px, transparent 1px);
  background-position: 0 -1px;
  background-size: 100% var(--row);
}

.demo__times + .demo__column {
  border-inline-start: 2px solid var(--ink);
}

.demo__picked {
  position: absolute;
  inset-inline: 6% 12%;
  top: var(--row);
  height: calc(var(--row) * 1.5);
}

.demo__taken {
  position: absolute;
  inset-inline: 6% 12%;
  top: calc(var(--row) * 0.5);
  height: calc(var(--row) * 1.5);
  padding: 0.125rem 0.375rem;
  border: 2px solid var(--ink);
  background-color: var(--secondary);
  font-weight: 700;
}
</style>
