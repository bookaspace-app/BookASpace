<script setup lang="ts">
import { useVirtualizer } from '@tanstack/vue-virtual'
import { addDaysIn, startOfDayIn } from '~/lib/slots'
import type { ScheduleEntry } from '~/lib/timeline'

// Bookings under the day they are on, in the order they are given. Only those on show are drawn, as there can be thousands.
const props = defineProps<{
  bookings: ScheduleEntry[]
  now: Date
  timeZone: string
  loading?: boolean
  /** What to say when there are none */
  empty: string
}>()

const { tf, longDay, longDayOfYear, year } = useScheduleFormatter(() => props.timeZone)
const today = computed(() => startOfDayIn(props.now, props.timeZone).getTime())
const nearby = computed(() => new Map([
  [today.value, 'Today'],
  [addDaysIn(new Date(today.value), 1, props.timeZone).getTime(), 'Tomorrow'],
  [addDaysIn(new Date(today.value), -1, props.timeZone).getTime(), 'Yesterday'],
]))

type Line = { key: string, day: number, count: number } | { key: string, booking: ScheduleEntry }
const lines = computed(() => {
  const list: Line[] = []
  let heading: { key: string, day: number, count: number } | undefined
  for (const booking of props.bookings) {
    const day = startOfDayIn(booking.startDateTime, props.timeZone).getTime()
    if (heading?.day !== day) {
      heading = { key: `day-${day}`, day, count: 0 }
      list.push(heading)
    }
    heading.count++
    list.push({ key: booking.id, booking })
  }
  return list
})

function nameOf(day: number) {
  const date = new Date(day)
  return (year.value.format(date) === year.value.format(props.now) ? longDay : longDayOfYear).value.format(date)
}

const isUnderway = (booking: ScheduleEntry) => booking.startDateTime <= props.now && booking.endDateTime > props.now

const scroller = useTemplateRef<HTMLElement>('scroller')
const virtualizer = useVirtualizer(computed(() => ({
  count: lines.value.length,
  getScrollElement: () => scroller.value,
  estimateSize: (index: number) => ('booking' in lines.value[index]! ? 41 : 33),
  getItemKey: (index: number) => lines.value[index]?.key ?? index,
  overscan: 12,
})))
const drawn = computed(() => virtualizer.value.getVirtualItems().flatMap((item) => {
  const line = lines.value[item.index]
  return line ? [{ line, item }] : []
}))
const above = computed(() => drawn.value[0]?.item.start ?? 0)
const below = computed(() => virtualizer.value.getTotalSize() - (drawn.value.at(-1)?.item.end ?? 0))

function measure(element: unknown) {
  if (element instanceof HTMLElement) {
    virtualizer.value.measureElement(element)
  }
}
</script>

<template>
  <div
    ref="scroller"
    class="min-h-0 shrink overflow-auto border-2 border-ink bg-card text-sm"
    :aria-busy="loading"
  >
    <p
      class="sr-only"
      role="status"
    >
      {{ loading ? '' : bookings.length === 1 ? '1 booking' : `${bookings.length || 'No'} bookings` }}
    </p>

    <div
      v-if="loading && !bookings.length"
      class="space-y-4 p-4"
    >
      <Skeleton
        v-for="n in 6"
        :key="n"
        class="h-5 w-full"
      />
    </div>
    <p
      v-else-if="!bookings.length"
      class="px-4 py-10 text-center font-semibold"
    >
      {{ empty }}
    </p>

    <ul
      v-else
      :style="{ paddingTop: `${above}px`, paddingBottom: `${Math.max(below, 0)}px` }"
    >
      <li
        v-for="{ line, item } in drawn"
        :key="line.key"
        :ref="measure"
        :data-index="item.index"
      >
        <h2
          v-if="'day' in line"
          class="flex items-baseline gap-2 border-b border-border bg-muted px-3 py-1.5 sm:px-4"
          :class="item.index && 'border-t border-t-ink'"
        >
          <span
            v-if="nearby.has(line.day)"
            class="font-bold"
          >{{ nearby.get(line.day) }}</span>
          <span :class="nearby.has(line.day) ? 'text-muted-foreground' : 'font-bold'">{{ nameOf(line.day) }}</span>
          <span class="ms-auto text-xs text-muted-foreground tabular-nums">{{ line.count }}<span class="sr-only"> {{ line.count === 1 ? 'booking' : 'bookings' }}</span></span>
        </h2>

        <!-- The link is over all of the row -->
        <div
          v-else
          class="relative grid grid-cols-[minmax(0,1fr)_auto] items-center gap-x-4 border-b border-border px-3 py-2.5 hover:bg-accent/60 has-focus-visible:bg-accent/60 sm:grid-cols-[11rem_minmax(0,3fr)_minmax(0,2fr)_minmax(0,2fr)] sm:px-4"
        >
          <span class="whitespace-nowrap tabular-nums max-sm:col-span-2 max-sm:text-muted-foreground">
            {{ tf.format(line.booking.startDateTime) }} – {{ tf.format(line.booking.endDateTime) }}
          </span>
          <span class="flex min-w-0 items-center gap-2">
            <NuxtLink
              :to="line.booking.to"
              class="truncate font-semibold -outline-offset-2 after:absolute after:inset-0"
            >{{ line.booking.title }}</NuxtLink>
            <Badge v-if="isUnderway(line.booking)">
              Now
            </Badge>
          </span>
          <span class="truncate max-sm:text-end">{{ line.booking.facilityName }}</span>
          <span class="flex min-w-0 items-center gap-2 max-sm:col-span-2">
            <span
              class="size-3 shrink-0 border-2 border-ink"
              :class="line.booking.mine ? 'bg-ink' : 'bg-secondary'"
              aria-hidden="true"
            />
            <span
              class="truncate"
              :class="line.booking.mine ? 'font-semibold' : 'text-muted-foreground'"
            >{{ line.booking.mine ? 'You' : line.booking.by }}</span>
          </span>
        </div>
      </li>
    </ul>
  </div>
</template>
