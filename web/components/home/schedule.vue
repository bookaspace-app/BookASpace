<script setup lang="ts">
import { DAY, clock, isOn, rooms, roomsFree, type HomeBooking } from '~/lib/home-building'

// The day in the building, with the time as a line that is dragged across it. Under the line is a range input as large as the schedule,
// which is what is dragged, focused and read out: the tab with the time is drawn over the input's own, which is as wide.
const hour = defineModel<number>({ required: true })
/** The name of the room that is pointed at, here or in the building */
const pointed = defineModel<string>('pointed')

const length = DAY.to - DAY.from
const hours = Array.from({ length: length + 1 }, (_, i) => DAY.from + i)

const along = (at: number) => `${(at - DAY.from) / length * 100}%`
const place = ({ from, to }: HomeBooking) => ({ left: along(from), width: `${(to - from) / length * 100}%` })

const free = computed(() => roomsFree(hour.value).map(room => room.name))
const valueText = computed(() => `${clock(hour.value)}. Free: ${free.value.length === rooms.length ? 'every room' : free.value.join(', ') || 'nothing'}`)

// The input is over the rows, so which of them is pointed at is worked out from how far down it is
const list = useTemplateRef('list')
function point(event: PointerEvent) {
  const box = list.value?.getBoundingClientRect()
  pointed.value = box && event.pointerType === 'mouse' ? rooms[Math.floor((event.clientY - box.top) / box.height * rooms.length)]?.name : undefined
}
</script>

<template>
  <div
    class="schedule relative border-2 border-ink bg-card"
    @pointermove="point"
    @pointerleave="pointed = undefined"
  >
    <div class="flex h-9 border-b-2 border-ink">
      <p class="flex w-(--names) shrink-0 items-center border-e-2 border-ink px-2 text-xs font-bold sm:px-3 sm:text-sm">
        {{ free.length }}<span class="max-sm:hidden">&nbsp;{{ free.length === 1 ? 'room' : 'rooms' }}</span>&nbsp;free
      </p>
      <div
        class="relative me-(--tab-half) flex-1"
        aria-hidden="true"
      >
        <span
          v-for="(at, i) in hours"
          :key="at"
          class="absolute top-1/2 -translate-y-1/2 text-xs text-muted-foreground tabular-nums"
          :class="[i ? '-translate-x-1/2' : 'ps-1 max-sm:hidden', i % 2 && 'max-sm:hidden', Math.abs(at - hour) < 1.1 && 'sm:max-xl:invisible', Math.abs(at - hour) < 0.8 && 'xl:invisible', Math.abs(at - hour) < 2.7 && 'max-sm:invisible']"
          :style="{ left: along(at) }"
        >{{ String(at).padStart(2, '0') }}</span>
      </div>
    </div>

    <ul ref="list">
      <li
        v-for="(room, row) in rooms"
        :key="room.name"
        class="flex h-(--row)"
        :class="[row && 'border-t border-border', pointed === room.name && 'bg-muted']"
      >
        <span class="flex w-(--names) shrink-0 items-center gap-2 border-e-2 border-ink px-2 text-xs whitespace-nowrap sm:px-3 sm:text-sm">
          <span class="truncate font-semibold">{{ room.name }}</span>
          <span class="ms-auto text-xs text-muted-foreground max-lg:hidden">{{ room.kind }}</span>
        </span>
        <span class="hours relative me-(--tab-half) min-w-0 flex-1">
          <!-- As it is in the app: a bar from when it starts to when it ends -->
          <span
            v-for="booking in room.bookings"
            :key="booking.title"
            class="absolute inset-y-0.75 flex items-center border-ink text-xs font-semibold"
            :class="[
              booking.picking ? 'border-2 bg-primary text-primary-foreground' : 'border bg-secondary',
              isOn(booking, hour) && !booking.picking && 'taken',
            ]"
            :style="place(booking)"
          >
            <span class="truncate px-1.5 max-sm:sr-only">{{ booking.title }}</span>
            <span class="sr-only">, {{ clock(booking.from) }} to {{ clock(booking.to) }}</span>
          </span>
        </span>
      </li>
    </ul>

    <!-- The hours, and as much more on each side as half the tab -->
    <div class="absolute inset-y-0 start-[calc(var(--names)-var(--tab-half))] end-0">
      <input
        v-model.number="hour"
        type="range"
        :min="DAY.from"
        :max="DAY.to"
        step="0.25"
        aria-label="Time of day"
        :aria-valuetext="valueText"
        class="peer absolute inset-0 size-full cursor-ew-resize touch-pan-y opacity-0"
      >
      <div
        class="tab absolute top-0.5 flex h-7 w-(--tab) -translate-x-1/2 items-center justify-center gap-0.5 bg-foreground text-sm font-bold text-background tabular-nums peer-focus-visible:outline-2 peer-focus-visible:outline-offset-2 peer-focus-visible:outline-ring"
        :style="{ '--at': (hour - DAY.from) / length }"
        aria-hidden="true"
      >
        <Icon
          name="lucide:chevron-left"
          class="-ms-1 size-3.5"
        />
        {{ clock(hour) }}
        <Icon
          name="lucide:chevron-right"
          class="-me-1 size-3.5"
        />
      </div>
      <div
        class="tab pointer-events-none absolute top-7.5 -bottom-1 -translate-x-1/2 border-s-2 border-foreground"
        :style="{ '--at': (hour - DAY.from) / length }"
      />
    </div>
  </div>
</template>

<style scoped>
.schedule {
  --names: 6.25rem;
  --row: 1.75rem;
  --tab: 5rem;
  --tab-half: calc(var(--tab) / 2);

  @media (width >= 40rem) {
    --names: 8rem;
    --row: 1.875rem;
  }

  @media (width >= 64rem) {
    --names: 14rem;
  }
}

.tab {
  left: calc(var(--tab-half) + (100% - var(--tab)) * var(--at));
  pointer-events: none;
}

.hours {
  background-image: linear-gradient(to right, var(--border) 1px, transparent 1px);
  background-size: calc(100% / 12) 100%;
}

/* What is on is as dark as the room that it fills */
.taken {
  background-color: var(--taken);
}

/* The input's own tab is where the drawn one is, and as wide only without its usual look */
input,
input::-webkit-slider-thumb {
  appearance: none;
}

input::-webkit-slider-thumb {
  width: 5rem;
  height: 15rem;
}

input::-moz-range-thumb {
  width: 5rem;
  height: 15rem;
}
</style>
