<script setup lang="ts">
import type { CalendarDate } from '@internationalized/date'
import { addDaysIn, dayOf, startOfDayIn, type BasketSlot, type Slot } from '~/lib/slots'
import { dayStarts, layoutTimeline, positionOf, slotAt, takenAt, type ScheduleEntry, type Span, type TimelineFacility } from '~/lib/timeline'

// Facilities down the side and days along the top, which go on for as long as they are scrolled either way, with each booking exactly as
// long as it is. Pressing where nothing is booked picks a time, which is in `picked`.
const props = defineProps<{
  bookings: ScheduleEntry[]
  /** When it isn't known what is booked, as that is still being asked */
  unknown: Span[]
  /** Those that can be booked */
  facilities: TimelineFacility[]
  now: Date
  timeZone: string
  slotMinutes: number
  /** Slots that are in the list already */
  queued: BasketSlot[]
  /** Only the facilities with something booked in the days that are on show */
  onlyBooked: boolean
}>()

defineSlots<{
  /** What to say when there are no facilities to show */
  empty: () => unknown
}>()

const picked = defineModel<Slot | undefined>('picked', { required: true })
/** The facilities that are shown, or none for all of them */
const chosen = defineModel<string[]>('chosen', { required: true })
/** The day at the left edge: it follows what is scrolled to, and is gone to when it is changed */
const day = defineModel<CalendarDate>('day', { required: true })
/** How many days fit in the width there is */
const days = defineModel<number>('days', { required: true })

const router = useRouter()
const { df, tf, weekday, weekdayName, month } = useScheduleFormatter(() => props.timeZone)

// How wide things are. An hour of one day can always be pressed; with more days than there is room for that, a day is pressed to go in to it.
const scroller = useTemplateRef<HTMLElement>('scroller')
const { width } = useElementSize(scroller)
const namesWidth = computed(() => width.value && width.value < 640 ? 104 : 160)
const viewWidth = computed(() => Math.max(width.value - namesWidth.value, 0))
const hourWidth = computed(() => Math.max(viewWidth.value / (days.value * 24), days.value === 1 ? 44 : 1.5))
const dayWidth = computed(() => hourWidth.value * 24)
const isFar = computed(() => hourWidth.value < 8)
/** Which hours have room for their name: every one, every second one and so on, or none */
const hourStep = computed(() => [1, 2, 3, 6, 12].find(step => step * hourWidth.value >= 40))
const hours = computed(() => hourStep.value ? Array.from({ length: 24 / hourStep.value }, (_, i) => i * hourStep.value!) : [])
const hourName = (hour: number) => `${hour % 12 || 12} ${hour < 12 ? 'am' : 'pm'}`

// Where it is scrolled to. The canvas is so many days either side of one in the middle, which is moved on, with what is scrolled to left where
// it is, before an edge is reached: there is always more of it. Only the days around those on show are drawn.
const REACH = 400
const MARGIN = 100
const middle = shallowRef(day.value)
/** The left edge, in days from the start of the canvas */
const along = ref(REACH)
const dayAt = (index: number) => middle.value.add({ days: index - REACH })
// A little over, as browsers round what is scrolled to
const firstIndex = computed(() => Math.floor(along.value + 2 / dayWidth.value))

function scrollToPlace() {
  if (scroller.value) scroller.value.scrollLeft = along.value * dayWidth.value
}

/** Moves the canvas so that it goes on in both directions from the day at `along` */
function recentre() {
  const off = firstIndex.value - REACH
  if (Math.abs(off) < REACH - MARGIN) return
  middle.value = middle.value.add({ days: off })
  along.value -= off
  scrollToPlace()
}

/** The day in the address, if it is only there because it was scrolled to, and so isn't to be gone to */
let scrolledTo: string | undefined

/** Goes to a day: to when most facilities open, if it is a day at a time, or a little before now if it is today */
function goTo(to: CalendarDate) {
  scrolledTo = undefined
  let hour = 0
  if (days.value === 1) {
    const midnight = startOfDayIn(props.now, props.timeZone)
    const isToday = dayOf(props.now, props.timeZone).compare(to) === 0
    hour = isToday ? Math.max(positionOf(props.now, midnight, props.timeZone, 1) - 2, 0) : 7
  }
  along.value = to.compare(middle.value) + REACH + hour / 24
  recentre()
  scrollToPlace()
}
defineExpose({ goTo, isFar })

// The day is in the address, which browsers only let be changed so often
const { isPending: isTelling, start: tellSoon, stop: dontTell } = useTimeoutFn(() => {
  const first = dayAt(firstIndex.value)
  if (first.compare(day.value) !== 0) {
    scrolledTo = first.toString()
    day.value = first
  }
}, 350, { immediate: false })
// Changing the address would call off going to another page
onBeforeRouteLeave(dontTell)

function onScroll() {
  if (!isPlaced) return
  along.value = scroller.value!.scrollLeft / dayWidth.value
  recentre()
  if (!isTelling.value) tellSoon()
}

// Nothing can be gone to until it is known how wide a day is
let isPlaced = false
watch([() => day.value.toString(), dayWidth, width], ([to], [was]) => {
  if (!width.value) return
  if (!isPlaced || (to !== was && to !== scrolledTo)) {
    isPlaced = true
    goTo(day.value)
  }
  // The same time stays at the left edge when a day is made wider
  else scrollToPlace()
}, { flush: 'post' })

async function goIn(date: Date) {
  const to = dayOf(date, props.timeZone)
  days.value = 1
  day.value = to
  await nextTick()
  goTo(to)
}

// What is drawn: as many days as fit, and as many again before them and after, changed only when that many have been scrolled past
const drawnIndex = computed(() => (Math.floor(firstIndex.value / days.value) - 1) * days.value)
const drawnDays = computed(() => days.value * 4)
const start = computed(() => dayAt(drawnIndex.value).toDate(props.timeZone).getTime())
const from = computed(() => new Date(start.value))
const to = computed(() => addDaysIn(from.value, drawnDays.value, props.timeZone))
const dayColumns = computed(() => dayStarts(from.value, drawnDays.value, props.timeZone))
const drawnWidth = computed(() => drawnDays.value * dayWidth.value)
const isFirstOfMonth = (date: Date) => dayOf(date, props.timeZone).day === 1

const onShow = computed<Span>(() => ({
  from: dayAt(firstIndex.value).toDate(props.timeZone),
  to: dayAt(Math.ceil(along.value + viewWidth.value / dayWidth.value - 2 / dayWidth.value)).toDate(props.timeZone),
}))
const sections = computed(() => layoutTimeline<ScheduleEntry>({
  bookings: props.bookings,
  facilities: props.facilities,
  from: from.value,
  days: drawnDays.value,
  timeZone: props.timeZone,
  hourWidth: hourWidth.value,
  only: chosen.value,
  bookedIn: props.onlyBooked ? onShow.value : undefined,
}))

/** Pixels from the start of what is drawn, or from the edge of it for what is past that */
const position = (date: Date) => Math.min(Math.max(positionOf(date, from.value, props.timeZone, hourWidth.value), 0), drawnWidth.value)
const nowPosition = computed(() => position(props.now))
const isNowDrawn = computed(() => props.now >= from.value && props.now < to.value)
const drawnAt = (span: Span) => ({ left: `${position(span.from)}px`, width: `${position(span.to) - position(span.from)}px` })
const slotAtPlace = ({ start, end }: Slot) => drawnAt({ from: start, to: end })
const isDrawn = (span: Span) => span.from < to.value && span.to > from.value

// The days along the top can be dragged with a mouse, which has no other way to go sideways on some
let grabbedAt: number | undefined
function onGrab(event: PointerEvent) {
  if (event.pointerType !== 'mouse' || event.button !== 0) return
  grabbedAt = event.clientX
  ;(event.currentTarget as HTMLElement).setPointerCapture(event.pointerId)
}

function onDrag(event: PointerEvent) {
  if (grabbedAt === undefined) return
  // From where it was last, as the canvas can be moved under it
  scroller.value!.scrollLeft += grabbedAt - event.clientX
  grabbedAt = event.clientX
}

function onRelease() {
  grabbedAt = undefined
}

function describe({ startDateTime: start, endDateTime: end }: ScheduleEntry) {
  const sameDay = startOfDayIn(start, props.timeZone).getTime() === startOfDayIn(end, props.timeZone).getTime()
  return sameDay
    ? `${df.value.format(start)}, ${tf.value.format(start)} – ${tf.value.format(end)}`
    : `${df.value.format(start)}, ${tf.value.format(start)} – ${df.value.format(end)}, ${tf.value.format(end)}`
}

const isUnderway = (booking: ScheduleEntry) => booking.startDateTime <= props.now && booking.endDateTime > props.now

// Picking a time, by pressing where nothing is booked: an hour from there, or as long as is dragged out with a mouse
const HOUR = 3_600_000
const pointedAt = shallowRef<Slot>()
const slotLength = computed(() => props.slotMinutes * 60_000)
const isBookable = (facilityId: string) => !!props.facilities.some(f => f.id === facilityId)
/** From one slot to another, as far as it is free. Undefined if the one it is from isn't. */
function freeAround(facilityId: string, from: Date, to: Date): Slot | undefined {
  const taken = takenAt(facilityId, props.bookings, props.queued)
  const isUnknown = props.unknown.some(span => span.from <= from && span.to > from)
  if (from < props.now || isUnknown || !isBookable(facilityId) || taken.some(b => b.startDateTime <= from && b.endDateTime > from)) {
    return undefined
  }

  const midnight = startOfDayIn(from, props.timeZone)
  const before = Math.max(midnight.getTime(), props.now.getTime(), ...taken.filter(b => b.endDateTime <= from).map(b => b.endDateTime.getTime()))
  const after = Math.min(addDaysIn(midnight, 1, props.timeZone).getTime(), ...taken.filter(b => b.startDateTime > from).map(b => b.startDateTime.getTime()))
  let start = Math.min(from.getTime(), to.getTime())
  while (start < before) start += slotLength.value
  const end = Math.min(Math.max(from.getTime() + slotLength.value, to.getTime()), after)
  return { facilityId, start: new Date(start), end: new Date(end) }
}
const anHourFrom = (facilityId: string, start: Date) => freeAround(facilityId, start, new Date(start.getTime() + Math.max(HOUR, slotLength.value)))

const slotUnder = (event: MouseEvent) => {
  const { left } = (event.currentTarget as HTMLElement).getBoundingClientRect()
  return slotAt(event.clientX - left, from.value, props.timeZone, hourWidth.value, props.slotMinutes)
}

let dragFrom: Date | undefined
let dragged = false
function onPointerDown(event: PointerEvent) {
  dragged = false
  if (!isFar.value && event.pointerType === 'mouse' && event.button === 0 && event.target === event.currentTarget) {
    dragFrom = slotUnder(event)
    ;(event.currentTarget as HTMLElement).setPointerCapture(event.pointerId)
  }
}

function onPointerMove(event: PointerEvent, facilityId: string) {
  if (isFar.value || event.pointerType !== 'mouse') return

  const under = slotUnder(event)
  if (!dragFrom) {
    pointedAt.value = event.target === event.currentTarget ? anHourFrom(facilityId, under) : undefined
  }
  else if (dragged || under.getTime() !== dragFrom.getTime()) {
    // The slot that is under it is included, whichever way it goes
    dragged = true
    pointedAt.value = undefined
    picked.value = freeAround(facilityId, dragFrom, under >= dragFrom ? new Date(under.getTime() + slotLength.value) : under) ?? picked.value
  }
}

function onClick(event: MouseEvent, facilityId: string) {
  dragFrom = undefined
  if (dragged || event.target !== event.currentTarget) return
  pointedAt.value = undefined
  if (isFar.value) return goIn(slotUnder(event))
  picked.value = anHourFrom(facilityId, slotUnder(event)) ?? picked.value
}

function onPointerLeave() {
  pointedAt.value = undefined
}

const queuedIn = (facilityId: string) => props.queued.filter(slot => slot.facilityId === facilityId && isDrawn({ from: slot.start, to: slot.end }))
const times = (slot: Slot) => `${tf.value.format(slot.start)} – ${tf.value.format(slot.end)}`
</script>

<template>
  <div
    ref="scroller"
    class="bleed min-h-56 flex-1 overflow-auto overscroll-x-contain border-b-2 border-ink bg-card -outline-offset-2"
    role="region"
    aria-label="Timeline"
    tabindex="0"
    @scroll.passive="onScroll"
  >
    <div
      class="relative flex min-h-full flex-col"
      :style="{
        'width': `${namesWidth + REACH * 2 * dayWidth}px`,
        '--names': `${namesWidth}px`,
        '--day': `${dayWidth}px`,
        '--hours': `${(hourStep ?? 24) * hourWidth}px`,
        '--drawn-from': `${drawnIndex * dayWidth}px`,
        '--drawn': `${drawnWidth}px`,
      }"
    >
      <!-- Behind the bookings: the hours and days, what has been, and now -->
      <div class="pointer-events-none absolute top-0 bottom-0 left-[calc(var(--names)+var(--drawn-from))] w-(--drawn)">
        <div
          class="hatched absolute inset-y-0 left-0"
          :style="{ width: `${nowPosition}px` }"
        />
        <div
          v-for="span in unknown.filter(isDrawn)"
          :key="span.from.getTime()"
          class="absolute inset-y-0 animate-pulse bg-muted motion-reduce:animate-none"
          :style="drawnAt(span)"
          data-testid="unknown"
        />
        <div class="grid-lines absolute inset-0" />
        <div
          v-if="isNowDrawn"
          class="absolute inset-y-0 w-0.5 bg-destructive"
          :style="{ left: `${nowPosition}px` }"
          data-testid="now-marker"
        />
      </div>

      <!-- Days and hours -->
      <div class="sticky top-0 z-30 flex border-b-2 border-ink bg-card">
        <div class="sticky left-0 z-40 w-(--names) shrink-0 border-r-2 border-ink bg-card" />
        <div
          class="ms-(--drawn-from) flex w-(--drawn) shrink-0 cursor-grab touch-pan-x select-none active:cursor-grabbing"
          @pointerdown="onGrab"
          @pointermove="onDrag"
          @pointerup="onRelease"
          @pointercancel="onRelease"
        >
          <div
            v-for="column in dayColumns"
            :key="column.getTime()"
            class="w-(--day) shrink-0 border-l border-ink"
            :data-day="dayOf(column, timeZone).toString()"
          >
            <template v-if="hours.length">
              <div class="type-title sticky left-(--names) w-max px-2 pt-1 text-sm">
                {{ weekday.format(column) }}
              </div>
              <div class="flex">
                <span
                  v-for="hour in hours"
                  :key="hour"
                  class="w-(--hours) shrink-0 border-l border-border py-0.5 pl-1 text-[11px] whitespace-nowrap text-muted-foreground tabular-nums first:border-l-0"
                >{{ hourName(hour) }}</span>
              </div>
            </template>
            <div
              v-else
              class="overflow-hidden px-1 pt-1 pb-0.5"
              :aria-label="weekday.format(column)"
            >
              <div class="type-title text-sm tabular-nums">
                {{ dayOf(column, timeZone).day }}
              </div>
              <div
                class="text-[11px] whitespace-nowrap"
                :class="isFirstOfMonth(column) ? 'font-bold' : 'text-muted-foreground'"
              >
                {{ isFirstOfMonth(column) ? month.format(column) : weekdayName.format(column) }}
              </div>
            </div>
          </div>
        </div>
      </div>

      <div
        v-if="!sections.length"
        class="sticky left-0 flex justify-center"
        :style="{ width: `${width}px` }"
      >
        <slot name="empty" />
      </div>

      <template
        v-for="section in sections"
        :key="section.group"
      >
        <div class="relative flex w-full shrink-0 border-b border-border bg-muted">
          <span class="sticky left-0 px-3 py-0.5 text-xs font-semibold text-muted-foreground">
            {{ section.group }}
          </span>
        </div>

        <div
          v-for="row in section.rows"
          :key="row.facilityId"
          class="relative flex h-11 shrink-0 border-b border-border"
        >
          <button
            type="button"
            class="sticky left-0 z-10 w-(--names) shrink-0 border-r-2 border-ink bg-card px-2 text-left text-xs font-semibold sm:text-sm -outline-offset-2 hover:bg-accent sm:px-3"
            :title="chosen.includes(row.facilityId) ? 'Show all facilities' : `Only show ${row.name}`"
            @click="chosen = chosen.length === 1 && chosen[0] === row.facilityId ? [] : [row.facilityId]"
          >
            <span class="line-clamp-2 leading-tight wrap-break-word">{{ row.name }}</span>
          </button>

          <!-- Pressed where nothing is booked, it picks a time. The keyboard has "Book a space" for that. -->
          <div
            class="relative ms-(--drawn-from) w-(--drawn) shrink-0"
            :class="isFar ? 'cursor-zoom-in' : isBookable(row.facilityId) && 'cursor-cell'"
            :data-facility="row.facilityId"
            @pointerdown="onPointerDown"
            @pointermove="onPointerMove($event, row.facilityId)"
            @pointerleave="onPointerLeave"
            @click="onClick($event, row.facilityId)"
          >
            <div
              v-if="pointedAt?.facilityId === row.facilityId"
              class="pointer-events-none absolute inset-y-1 flex items-center overflow-hidden border-2 border-dashed border-ink bg-accent px-1.5 text-xs font-semibold whitespace-nowrap text-accent-foreground"
              :style="slotAtPlace(pointedAt)"
            >
              {{ tf.format(pointedAt.start) }}
            </div>
            <div
              v-for="slot in queuedIn(row.facilityId)"
              :key="slot.id"
              class="hatched pointer-events-none absolute inset-y-1 flex items-center overflow-hidden border-2 border-dashed border-ink bg-card px-1 text-xs font-semibold [--border:var(--primary)]"
              :style="slotAtPlace(slot)"
            >
              <span class="truncate bg-card px-0.5">In your list</span>
            </div>
            <div
              v-if="picked?.facilityId === row.facilityId && isDrawn({ from: picked.start, to: picked.end })"
              class="pointer-events-none absolute inset-y-1 z-1 flex items-center overflow-hidden border-2 border-ink bg-primary px-1.5 text-xs font-bold whitespace-nowrap text-primary-foreground tabular-nums"
              :style="slotAtPlace(picked)"
              data-testid="picked"
            >
              <!-- What is along the bottom says when, where there is no room to here -->
              <template v-if="position(picked.end) - position(picked.start) > 140">
                {{ times(picked) }}
              </template>
            </div>

            <Tooltip
              v-for="block in row.blocks"
              :key="block.booking.id"
              :delay-duration="100"
            >
              <TooltipTrigger as-child>
                <button
                  type="button"
                  class="absolute inset-y-1 cursor-pointer overflow-clip border-2 border-ink text-left text-xs font-semibold"
                  :class="block.booking.mine ? 'bg-ink text-background' : 'bg-secondary hover:bg-accent'"
                  :style="{ left: `${block.left}px`, width: `${Math.max(block.width, 6)}px` }"
                  :aria-label="`${row.name}: ${block.booking.title}, ${describe(block.booking)}${isUnderway(block.booking) ? ', in progress' : ''}${block.booking.mine ? ', yours' : ''}`"
                  @click="router.push(block.booking.to)"
                >
                  <!-- In sight for as long as any of the booking is -->
                  <span
                    v-if="block.width > 40"
                    class="sticky left-(--names) line-clamp-2 w-fit max-w-full px-1.5 leading-[1.15] wrap-break-word"
                  >{{ block.booking.title }}</span>
                </button>
              </TooltipTrigger>

              <TooltipContent class="space-y-0.5 py-2">
                <p class="font-bold">
                  {{ block.booking.title }}
                </p>
                <p>{{ row.name }}</p>
                <p>{{ describe(block.booking) }}</p>
                <p v-if="block.booking.contact">
                  {{ block.booking.contact }}
                </p>
                <p
                  v-if="block.booking.mine || block.booking.by"
                  class="opacity-80"
                >
                  Booked by {{ block.booking.mine ? 'you' : block.booking.by }}
                </p>
              </TooltipContent>
            </Tooltip>
          </div>
        </div>
      </template>

      <!-- The side goes on down to the bottom, as the days do -->
      <div class="flex flex-1">
        <div class="sticky left-0 z-10 w-(--names) border-r-2 border-ink bg-card" />
      </div>
    </div>
  </div>
</template>

<style scoped>
/* Hours in pencil, and days in ink */
.grid-lines {
  background-image:
    repeating-linear-gradient(to right, var(--ink) 0 1px, transparent 1px var(--day)),
    repeating-linear-gradient(to right, var(--border) 0 1px, transparent 1px var(--hours));
}
</style>
