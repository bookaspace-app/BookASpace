<script setup lang="ts">
import { useGetBooking, useGetFacility, type BookingWithUser } from '~/api'
import { addDays, overlaps, startOfDay } from '~/composables/booking-slots'

definePageMeta({
  layout: 'app',
})

type Booking = BookingWithUser

interface Block {
  booking: Booking
  left: number
  width: number
}

interface Row {
  facility: string
  blocks: Block[]
}

const HOUR_WIDTH = 48
const DAY_WIDTH = HOUR_WIDTH * 24
const HOURS = Array.from({ length: 24 }, (_, i) => i)

const router = useRouter()
const { df, tf } = useFormatter()

const { data: facilities, isPending: facilitiesIsPending } = useGetFacility()
const { data: bookings, isPending: bookingsIsPending, error } = useGetBooking()

const now = useNow({ interval: 60_000 })

const rangeOptions = [
  { label: '3 days', value: 3 },
  { label: '7 days', value: 7 },
  { label: '14 days', value: 14 },
  { label: '30 days', value: 30 },
]

// Filters live in the URL so a filtered timeline can be bookmarked or shared
const facilityQuery = useRouteQuery<string | string[] | null | undefined, string[]>('facility', [], {
  transform: {
    get: value => (Array.isArray(value) ? value : value ? [value] : []),
    set: value => value,
  },
})
const rangeQuery = useRouteQuery<string | string[] | null | undefined, number>('days', '7', {
  transform: {
    get: (value) => {
      const days = Number(Array.isArray(value) ? value[0] : value)
      return rangeOptions.some(o => o.value === days) ? days : 7
    },
    set: value => String(value),
  },
})
const onlyBooked = ref(false)

const groupByFacility = computed(() => {
  const groups = new Map<string, string>()
  for (const facility of facilities.value ?? []) {
    if (facility.name) groups.set(facility.name, facility.category ?? 'Other')
  }
  return groups
})

const facilityItems = computed(() => {
  const groups = new Map<string, string[]>()
  for (const [name, group] of groupByFacility.value) {
    groups.set(group, [...(groups.get(group) ?? []), name])
  }
  return [...groups].map(([label, names]) => ({ label, options: names.map(name => ({ label: name, value: name })) }))
})

const selectedFacilities = computed({
  get: () => facilityQuery.value,
  set: (value: string[]) => { facilityQuery.value = value },
})

const days = computed(() => rangeQuery.value)

// The window starts at the beginning of today, so the "now" marker is always in view
const windowStart = computed(() => startOfDay(now.value))
const windowEnd = computed(() => addDays(windowStart.value, days.value))
const totalWidth = computed(() => days.value * DAY_WIDTH)

const dayColumns = computed(() => Array.from({ length: days.value }, (_, i) => addDays(windowStart.value, i)))

function positionOf(date: Date) {
  return ((date.getTime() - windowStart.value.getTime()) / (60 * 60 * 1000)) * HOUR_WIDTH
}

// Bookings that haven't finished yet, by facility
const upcoming = computed(() => {
  const window = { start: windowStart.value, end: windowEnd.value }
  const byFacility = new Map<string, Block[]>()

  for (const booking of bookings.value ?? []) {
    const { facilityName, startDateTime, endDateTime } = booking
    if (!facilityName || !startDateTime || !endDateTime || endDateTime <= now.value) continue
    if (!overlaps({ start: startDateTime, end: endDateTime }, window)) continue

    const left = Math.max(positionOf(startDateTime), 0)
    const right = Math.min(positionOf(endDateTime), totalWidth.value)
    byFacility.set(facilityName, [...(byFacility.get(facilityName) ?? []), { booking, left, width: right - left }])
  }

  for (const blocks of byFacility.values()) {
    blocks.sort((a, b) => a.left - b.left)
  }
  return byFacility
})

const rows = computed<Row[]>(() => {
  // Facilities that no longer exist can still have bookings
  const names = new Set([...groupByFacility.value.keys(), ...upcoming.value.keys()])
  const selected = selectedFacilities.value

  return [...names]
    .filter(name => !selected.length || selected.includes(name))
    .map(facility => ({ facility, blocks: upcoming.value.get(facility) ?? [] }))
    .filter(row => !onlyBooked.value || row.blocks.length > 0)
})

const sections = computed(() => {
  const groups = new Map<string, Row[]>()
  for (const row of rows.value) {
    const group = groupByFacility.value.get(row.facility) ?? 'Other'
    groups.set(group, [...(groups.get(group) ?? []), row])
  }
  return [...groups].map(([group, groupRows]) => ({ group, rows: groupRows }))
})

const upcomingCount = computed(() => rows.value.reduce((sum, row) => sum + row.blocks.length, 0))
const hasFilters = computed(() => selectedFacilities.value.length > 0 || onlyBooked.value)
const isPending = computed(() => bookingsIsPending.value || facilitiesIsPending.value)

const nowPosition = computed(() => positionOf(now.value))

// Timeline is scrolled so that "now" is at the left, once the data has loaded
const scroller = useTemplateRef('scroller')
function scrollToNow() {
  scroller.value?.scrollTo({ left: Math.max(nowPosition.value - HOUR_WIDTH * 2, 0) })
}
watch([isPending, days], async () => {
  if (isPending.value) return
  await nextTick()
  scrollToNow()
}, { immediate: true, flush: 'post' })

function clearFilters() {
  focusNext('#facility-filter')
  selectedFacilities.value = []
  onlyBooked.value = false
}

function toggleFacility(name: string) {
  selectedFacilities.value = selectedFacilities.value.includes(name)
    ? selectedFacilities.value.filter(f => f !== name)
    : [...selectedFacilities.value, name]
}

function describe(booking: Booking) {
  if (!booking.startDateTime || !booking.endDateTime) return ''
  const { startDateTime: start, endDateTime: end } = booking
  const sameDay = startOfDay(start).getTime() === startOfDay(end).getTime()
  return sameDay
    ? `${df.format(start)}, ${tf.format(start)} – ${tf.format(end)}`
    : `${df.format(start)}, ${tf.format(start)} – ${df.format(end)}, ${tf.format(end)}`
}

function isUnderway(booking: Booking) {
  return !!booking.startDateTime && booking.startDateTime <= now.value
}

function open(booking: Booking) {
  if (booking.id) router.push(`/booking/${booking.id}`)
}
</script>

<template>
  <AppPage
    title="Timeline"
    :count="isPending ? undefined : upcomingCount"
  >
    <template #actions>
      <Button as-child>
        <NuxtLink to="/booking/new">
          <Icon name="lucide:plus" />
          New
        </NuxtLink>
      </Button>
    </template>

    <div class="flex flex-wrap items-center gap-3">
      <AppPicker
        id="facility-filter"
        v-model="selectedFacilities"
        :items="facilityItems"
        multiple
        icon="lucide:building-2"
        placeholder="All facilities"
        aria-label="Filter by facility"
        class="flex-1 sm:w-72 sm:flex-none"
      />

      <Select v-model="rangeQuery">
        <SelectTrigger
          aria-label="Days to show"
          class="w-36"
        >
          <Icon name="lucide:calendar-range" />
          <SelectValue />
        </SelectTrigger>
        <SelectContent>
          <SelectItem
            v-for="option in rangeOptions"
            :key="option.value"
            :value="option.value"
          >
            {{ option.label }}
          </SelectItem>
        </SelectContent>
      </Select>

      <AppSwitchField
        v-model="onlyBooked"
        label="Only with bookings"
      />

      <Button
        variant="ghost"
        aria-label="Clear filters"
        :disabled="!hasFilters"
        @click="clearFilters"
      >
        <Icon name="lucide:funnel-x" />
        <span class="max-sm:hidden">Clear</span>
      </Button>

      <Button
        variant="secondary"
        class="ml-auto"
        @click="scrollToNow"
      >
        <Icon name="lucide:locate-fixed" />
        Now
      </Button>
    </div>

    <div
      v-if="selectedFacilities.length"
      class="flex flex-wrap items-center gap-2"
    >
      <Button
        v-for="name in selectedFacilities"
        :key="name"
        variant="secondary"
        size="xs"
        :aria-label="`Remove ${name} from the filter`"
        @click="toggleFacility(name); focusNext('#facility-filter')"
      >
        {{ name }}
        <Icon name="lucide:x" />
      </Button>
    </div>

    <Alert
      v-if="error"
      variant="destructive"
    >
      <Icon name="lucide:circle-alert" />
      <AlertTitle>Couldn't load the bookings</AlertTitle>
      <AlertDescription>{{ getErrorReasons(error)[0] ?? 'Try again.' }}</AlertDescription>
    </Alert>

    <div
      v-if="isPending"
      class="flex flex-1 items-center justify-center"
    >
      <Spinner class="size-6" />
    </div>

    <Empty v-else-if="!sections.length">
      <EmptyHeader>
        <EmptyMedia variant="icon">
          <Icon name="lucide:calendar-x" />
        </EmptyMedia>
        <EmptyTitle>No facilities to show.</EmptyTitle>
      </EmptyHeader>
      <EmptyContent v-if="hasFilters">
        <Button
          variant="outline"
          @click="clearFilters"
        >
          Clear filters
        </Button>
      </EmptyContent>
    </Empty>

    <div
      v-else
      ref="scroller"
      class="min-h-72 flex-1 overflow-auto border-2 border-ink bg-card"
    >
      <div
        class="relative"
        :style="{ width: `calc(10rem + ${totalWidth}px)` }"
      >
        <!-- Days and hours -->
        <div class="sticky top-0 z-30 flex border-b-2 border-ink bg-card">
          <div class="sticky left-0 z-40 w-40 shrink-0 border-r-2 border-ink bg-card" />
          <div
            v-for="day in dayColumns"
            :key="day.getTime()"
            class="shrink-0 border-r border-ink"
            :style="{ width: `${DAY_WIDTH}px` }"
          >
            <div class="type-title sticky left-40 w-max px-2 py-1.5 text-sm">
              {{ df.format(day) }}
            </div>
            <div class="flex">
              <span
                v-for="hour in HOURS"
                :key="hour"
                class="shrink-0 border-l border-border pl-1 text-[11px] text-muted-foreground tabular-nums"
                :style="{ width: `${HOUR_WIDTH}px` }"
              >
                <template v-if="hour % 3 === 0">{{ String(hour).padStart(2, '0') }}</template>
              </span>
            </div>
          </div>
        </div>

        <!-- Now marker, behind the bookings -->
        <div
          class="pointer-events-none absolute top-0 bottom-0 w-0.5 bg-destructive"
          :style="{ left: `calc(10rem + ${nowPosition}px)` }"
          data-testid="now-marker"
        />

        <template
          v-for="section in sections"
          :key="section.group"
        >
          <div class="sticky left-0 z-10 flex w-full border-b border-ink bg-muted">
            <span class="sticky left-0 px-3 py-1 text-xs font-semibold">
              {{ section.group }}
            </span>
          </div>

          <div
            v-for="row in section.rows"
            :key="row.facility"
            class="flex h-16 border-b border-border"
          >
            <button
              type="button"
              class="sticky left-0 z-10 w-40 shrink-0 truncate border-r-2 border-ink bg-card px-3 text-left text-sm font-semibold -outline-offset-2 hover:bg-accent"
              :title="selectedFacilities.includes(row.facility) ? 'Show all facilities' : `Only show ${row.facility}`"
              @click="selectedFacilities = selectedFacilities.length === 1 && selectedFacilities[0] === row.facility ? [] : [row.facility]"
            >
              {{ row.facility }}
            </button>

            <div
              class="relative shrink-0"
              :style="{
                'width': `${totalWidth}px`,
                'backgroundImage': 'repeating-linear-gradient(to right, transparent 0, transparent calc(var(--day) - 1px), var(--ink) calc(var(--day) - 1px), var(--ink) var(--day))',
                '--day': `${DAY_WIDTH}px`,
              }"
            >
              <Tooltip
                v-for="block in row.blocks"
                :key="block.booking.id"
                :delay-duration="100"
              >
                <TooltipTrigger as-child>
                  <!-- A solid for each booking: orange once it is underway -->
                  <button
                    type="button"
                    class="solid absolute top-2 bottom-3.5 text-left text-xs font-semibold"
                    :class="isUnderway(block.booking)
                      ? 'solid-primary bg-primary text-primary-foreground'
                      : 'bg-secondary hover:bg-accent'"
                    :style="{ left: `${block.left}px`, width: `${Math.max(block.width, 4)}px` }"
                    :aria-label="`${row.facility}: ${block.booking.title}, ${describe(block.booking)}`"
                    @click="open(block.booking)"
                  >
                    <span class="line-clamp-2 px-1.5 leading-tight wrap-break-word">{{ block.booking.title }}</span>
                  </button>
                </TooltipTrigger>

                <TooltipContent class="space-y-0.5 py-2">
                  <p class="font-bold">
                    {{ block.booking.title }}
                  </p>
                  <p>{{ row.facility }}</p>
                  <p>{{ describe(block.booking) }}</p>
                  <p v-if="block.booking.contactName">
                    {{ block.booking.contactName }} ({{ block.booking.contactPhone }})
                  </p>
                  <p
                    v-if="block.booking.user?.name"
                    class="opacity-80"
                  >
                    Booked by {{ block.booking.user.name }}
                  </p>
                </TooltipContent>
              </Tooltip>
            </div>
          </div>
        </template>
      </div>
    </div>
  </AppPage>
</template>
