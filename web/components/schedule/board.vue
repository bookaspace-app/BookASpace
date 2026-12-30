<script setup lang="ts">
import { addDaysIn, startOfDayIn, type BasketSlot, type Slot } from '~/lib/slots'
import { HOUR_WIDTH, dayStarts, hoursToDraw, layoutTimeline, positionOf, slotAt, takenAt, type Scale, type ScheduleEntry, type TimelineFacility } from '~/lib/timeline'

// Facilities down the side and hours along the top, with each booking exactly as long as it is. Pressing where nothing is booked picks a
// time, which is in `picked`.
const props = defineProps<{
  bookings: ScheduleEntry[]
  /** Those that can be booked */
  facilities: TimelineFacility[]
  from: Date
  days: number
  now: Date
  timeZone: string
  slotMinutes: number
  /** Slots that are in the list already */
  queued: BasketSlot[]
  onlyBooked: boolean
  /** The width there is for it */
  width: number
}>()

const picked = defineModel<Slot | undefined>('picked', { required: true })
/** The facilities that are shown, or none for all of them */
const chosen = defineModel<string[]>('chosen', { required: true })

const router = useRouter()
const { df, tf } = useScheduleFormatter(() => props.timeZone)

const to = computed(() => addDaysIn(props.from, props.days, props.timeZone))
const isToday = computed(() => props.now >= props.from)
const dayColumns = computed(() => dayStarts(props.from, props.days, props.timeZone))

// A day is as wide as the page, so that all of it is seen at once. More than one goes on to the side.
const namesWidth = computed(() => props.width && props.width < 640 ? 104 : 160)
const scale = computed<Scale>(() => {
  const visible = props.bookings.filter(b => b.endDateTime > props.now && b.startDateTime < to.value && b.endDateTime > props.from)
  const hours = hoursToDraw(visible, props.timeZone, isToday.value ? props.now : undefined)
  // The lines round it are 4px
  const fits = (props.width - 4 - namesWidth.value) / (hours.to - hours.from)
  return { ...hours, hourWidth: props.days === 1 ? Math.max(fits, 44) : HOUR_WIDTH }
})
const hours = computed(() => Array.from({ length: scale.value.to - scale.value.from }, (_, i) => scale.value.from + i))
const dayWidth = computed(() => hours.value.length * scale.value.hourWidth)
const totalWidth = computed(() => props.days * dayWidth.value)
const hourName = (hour: number) => `${hour % 12 || 12} ${hour < 12 ? 'am' : 'pm'}`

const sections = computed(() => layoutTimeline<ScheduleEntry>({ ...props, scale: scale.value, only: chosen.value }))

const along = (date: Date) => positionOf(date, props.from, props.timeZone, scale.value)
const nowPosition = computed(() => along(props.now))

// "Now" is near the left to start with, if it isn't on show anyway
const scroller = useTemplateRef('scroller')
function scrollToNow() {
  scroller.value?.scrollTo({ left: isToday.value ? Math.max(nowPosition.value - scale.value.hourWidth * 2, 0) : 0 })
}
watch([() => props.days, () => props.from.getTime()], scrollToNow, { flush: 'post' })
onMounted(scrollToNow)
defineExpose({ scrollToNow })

function describe({ startDateTime: start, endDateTime: end }: ScheduleEntry) {
  const sameDay = startOfDayIn(start, props.timeZone).getTime() === startOfDayIn(end, props.timeZone).getTime()
  return sameDay
    ? `${df.value.format(start)}, ${tf.value.format(start)} – ${tf.value.format(end)}`
    : `${df.value.format(start)}, ${tf.value.format(start)} – ${df.value.format(end)}, ${tf.value.format(end)}`
}

const isUnderway = (booking: ScheduleEntry) => booking.startDateTime <= props.now

// Picking a time, by pressing where nothing is booked: an hour from there, or as long as is dragged out with a mouse
const HOUR = 3_600_000
const pointedAt = shallowRef<Slot>()
const slotLength = computed(() => props.slotMinutes * 60_000)
const isBookable = (facilityId: string) => !!props.facilities.some(f => f.id === facilityId)
/** From one slot to another, as far as it is free. Undefined if the one it is from isn't. */
function freeAround(facilityId: string, from: Date, to: Date): Slot | undefined {
  const taken = takenAt(facilityId, props.bookings, props.queued)
  if (from < props.now || !isBookable(facilityId) || taken.some(b => b.startDateTime <= from && b.endDateTime > from)) {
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
  return slotAt(event.clientX - left, props.from, props.timeZone, scale.value, props.slotMinutes)
}

let dragFrom: Date | undefined
let dragged = false
function onPointerDown(event: PointerEvent) {
  dragged = false
  if (event.pointerType === 'mouse' && event.button === 0 && event.target === event.currentTarget) {
    dragFrom = slotUnder(event)
    ;(event.currentTarget as HTMLElement).setPointerCapture(event.pointerId)
  }
}

function onPointerMove(event: PointerEvent, facilityId: string) {
  if (event.pointerType !== 'mouse') return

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
  picked.value = anHourFrom(facilityId, slotUnder(event)) ?? picked.value
}

function onPointerLeave() {
  pointedAt.value = undefined
}

const drawnAt = ({ start, end }: Slot) => ({ left: `${along(start)}px`, width: `${along(end) - along(start)}px` })
const inWindow = (slot: Slot) => slot.start < to.value && slot.end > props.from
const queuedIn = (facilityId: string) => props.queued.filter(slot => slot.facilityId === facilityId && inWindow(slot))
const times = (slot: Slot) => `${tf.value.format(slot.start)} – ${tf.value.format(slot.end)}`
</script>

<template>
  <div
    ref="scroller"
    class="min-h-0 shrink overflow-auto border-2 border-ink bg-card"
  >
    <div
      class="relative"
      :style="{ 'width': `${namesWidth + totalWidth}px`, '--names': `${namesWidth}px`, '--day': `${dayWidth}px`, '--hour': `${scale.hourWidth}px` }"
    >
      <!-- Days and hours -->
      <div class="sticky top-0 z-30 flex border-b-2 border-ink bg-card">
        <div class="sticky left-0 z-40 w-(--names) shrink-0 border-r-2 border-ink bg-card" />
        <div
          v-for="day in dayColumns"
          :key="day.getTime()"
          class="w-(--day) shrink-0"
          :class="days > 1 && 'border-r border-ink'"
        >
          <!-- Which day it is, when there is only one, is said over it -->
          <div
            v-if="days > 1"
            class="type-title sticky left-(--names) w-max px-2 pt-1 text-sm"
          >
            {{ df.format(day) }}
          </div>
          <div class="flex">
            <span
              v-for="hour in hours"
              :key="hour"
              class="w-(--hour) shrink-0 border-l border-border py-0.5 pl-1 text-[11px] whitespace-nowrap text-muted-foreground tabular-nums"
            >
              <template v-if="days === 1 || hour % 3 === 0">{{ hourName(hour) }}</template>
            </span>
          </div>
        </div>
      </div>

      <!-- What has been, and now, behind the bookings -->
      <template v-if="isToday">
        <div
          class="hatched pointer-events-none absolute top-0 bottom-0 left-(--names)"
          :style="{ width: `${nowPosition}px` }"
        />
        <div
          class="pointer-events-none absolute top-0 bottom-0 w-0.5 bg-destructive"
          :style="{ left: `calc(var(--names) + ${nowPosition}px)` }"
          data-testid="now-marker"
        />
      </template>

      <template
        v-for="section in sections"
        :key="section.group"
      >
        <div class="relative flex w-full border-b border-border bg-muted">
          <span class="sticky left-0 px-3 py-0.5 text-xs font-semibold text-muted-foreground">
            {{ section.group }}
          </span>
        </div>

        <div
          v-for="row in section.rows"
          :key="row.facilityId"
          class="flex h-11 border-b border-border last:border-b-0"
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
            class="hours relative shrink-0"
            :class="isBookable(row.facilityId) && 'cursor-cell'"
            :style="{ width: `${totalWidth}px` }"
            :data-facility="row.facilityId"
            @pointerdown="onPointerDown"
            @pointermove="onPointerMove($event, row.facilityId)"
            @pointerleave="onPointerLeave"
            @click="onClick($event, row.facilityId)"
          >
            <div
              v-if="pointedAt?.facilityId === row.facilityId"
              class="pointer-events-none absolute inset-y-1 flex items-center overflow-hidden border-2 border-dashed border-ink bg-accent px-1.5 text-xs font-semibold whitespace-nowrap text-accent-foreground"
              :style="drawnAt(pointedAt)"
            >
              {{ tf.format(pointedAt.start) }}
            </div>
            <div
              v-for="slot in queuedIn(row.facilityId)"
              :key="slot.id"
              class="hatched pointer-events-none absolute inset-y-1 flex items-center overflow-hidden border-2 border-dashed border-ink bg-card px-1 text-xs font-semibold [--border:var(--primary)]"
              :style="drawnAt(slot)"
            >
              <span class="truncate bg-card px-0.5">In your list</span>
            </div>
            <div
              v-if="picked?.facilityId === row.facilityId && inWindow(picked)"
              class="pointer-events-none absolute inset-y-1 z-1 flex items-center overflow-hidden border-2 border-ink bg-primary px-1.5 text-xs font-bold whitespace-nowrap text-primary-foreground tabular-nums"
              :style="drawnAt(picked)"
              data-testid="picked"
            >
              <!-- What is along the bottom says when, where there is no room to here -->
              <template v-if="along(picked.end) - along(picked.start) > 140">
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
                  class="absolute inset-y-1 cursor-pointer overflow-hidden border-2 border-ink text-left text-xs font-semibold"
                  :class="block.booking.mine ? 'bg-ink text-background' : 'bg-secondary hover:bg-accent'"
                  :style="{ left: `${block.left}px`, width: `${Math.max(block.width, 6)}px` }"
                  :aria-label="`${row.name}: ${block.booking.title}, ${describe(block.booking)}${isUnderway(block.booking) ? ', underway' : ''}${block.booking.mine ? ', yours' : ''}`"
                  @click="router.push(block.booking.to)"
                >
                  <span class="line-clamp-2 px-1.5 leading-[1.15] wrap-break-word">{{ block.booking.title }}</span>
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
    </div>
  </div>
</template>

<style scoped>
/* Hours in pencil, and days in ink */
.hours {
  background-image:
    repeating-linear-gradient(to right, transparent 0 calc(var(--day) - 1px), var(--ink) calc(var(--day) - 1px) var(--day)),
    repeating-linear-gradient(to right, var(--border) 0 1px, transparent 1px var(--hour));
}
</style>
