<script setup lang="ts">
import { startOfDayIn, type KnownBooking, type Slot } from '~/lib/slots'
import { HOUR_WIDTH, WHOLE_DAY, slotAt } from '~/lib/timeline'

// The time that has been picked on the timeline, along the bottom of it: when it starts and ends can be changed here, to any time that is
// free, and it is gone on with from here. It is also what is in the list, when nothing is picked.
const props = defineProps<{
  facilityName?: string
  /** What the facility is booked for, which the time can't go over */
  bookings: Pick<KnownBooking, 'startDateTime' | 'endDateTime'>[]
  now: Date
  timeZone: string
  slotMinutes: number
  /** How many slots are in the list */
  listed: number
}>()

const emit = defineEmits<{
  add: []
  next: []
}>()

const slot = defineModel<Slot | undefined>({ required: true })

const { tf, weekday } = useScheduleFormatter(() => props.timeZone)

/** Every slot of the day it is on, midnight at the end of it included */
const times = computed(() => {
  if (!slot.value) return []
  const midnight = startOfDayIn(slot.value.start, props.timeZone)
  return Array.from({ length: 24 * 60 / props.slotMinutes + 1 }, (_, i) => slotAt(i * props.slotMinutes / 60 * HOUR_WIDTH, midnight, props.timeZone, WHOLE_DAY, props.slotMinutes))
})
const isFree = (time: Date) => !props.bookings.some(b => b.startDateTime <= time && b.endDateTime > time)
const starts = computed(() => times.value.slice(0, -1).filter(time => time >= props.now && isFree(time)))
const ends = computed(() => {
  const start = slot.value?.start
  if (!start) return []
  const next = props.bookings.filter(b => b.startDateTime > start).map(b => b.startDateTime.getTime())
  const last = Math.min(...next, Infinity)
  return times.value.filter(time => time > start && time.getTime() <= last)
})

function startAt(value: unknown) {
  if (!slot.value) return
  const length = slot.value.end.getTime() - slot.value.start.getTime()
  const start = new Date(String(value))
  slot.value = { ...slot.value, start, end: new Date(start.getTime() + length) }
  // As long as it was, or as long as there is room for
  const last = ends.value.findLast(end => end <= slot.value!.end) ?? ends.value[0]
  if (last) slot.value = { ...slot.value, end: last }
}

function endAt(value: unknown) {
  if (slot.value) slot.value = { ...slot.value, end: new Date(String(value)) }
}
</script>

<template>
  <section
    v-if="slot || listed"
    aria-label="Your pick"
    class="-mx-3 -mb-3 flex shrink-0 flex-wrap items-center gap-x-6 gap-y-3 border-t-2 border-ink bg-card px-3 py-3 sm:-mx-4 sm:-mb-4 sm:px-4"
  >
    <template v-if="slot">
      <div class="min-w-0">
        <p class="type-title truncate text-lg">
          {{ facilityName }}
        </p>
        <p class="text-sm tabular-nums">
          {{ weekday.format(slot.start) }}
        </p>
      </div>
      <div class="flex items-center gap-2 text-sm">
        <NativeSelect
          :model-value="slot.start.toISOString()"
          aria-label="From"
          class="font-semibold tabular-nums"
          @update:model-value="startAt"
        >
          <NativeSelectOption
            v-for="time in starts"
            :key="time.getTime()"
            :value="time.toISOString()"
          >
            {{ tf.format(time) }}
          </NativeSelectOption>
        </NativeSelect>
        to
        <NativeSelect
          :model-value="slot.end.toISOString()"
          aria-label="Until"
          class="font-semibold tabular-nums"
          @update:model-value="endAt"
        >
          <NativeSelectOption
            v-for="time in ends"
            :key="time.getTime()"
            :value="time.toISOString()"
          >
            {{ tf.format(time) }}
          </NativeSelectOption>
        </NativeSelect>
      </div>
    </template>
    <p
      v-else
      class="text-sm"
    >
      <span class="font-semibold">{{ listed }} {{ listed === 1 ? 'slot' : 'slots' }}</span> in your list. Pick another time, or continue.
    </p>

    <div class="flex flex-1 items-center justify-end gap-3 pe-1 max-sm:w-full">
      <Button
        v-if="slot"
        variant="ghost"
        size="icon"
        aria-label="Clear your pick"
        class="max-sm:order-first"
        @click="slot = undefined"
      >
        <Icon name="lucide:x" />
      </Button>
      <Button
        v-if="slot"
        variant="outline"
        @click="emit('add')"
      >
        Add to list
      </Button>
      <Button
        class="max-sm:flex-1 sm:px-8"
        @click="emit('next')"
      >
        {{ listed ? `Continue with ${listed + (slot ? 1 : 0)}` : 'Continue' }}
      </Button>
    </div>
  </section>
</template>
