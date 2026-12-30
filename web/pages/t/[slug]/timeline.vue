<script setup lang="ts">
import { useGetOrgBookings, useGetOrgFacilitiesBookable, type OrgBookingsBookingResponse } from '~/api'
import { addDaysIn, startOfDayIn } from '~/lib/slots'
import { DAY_WIDTH, HOUR_WIDTH, dayStarts, layoutTimeline, positionOf } from '~/lib/timeline'

definePageMeta({
  layout: 'tenant',
})

useHead({ title: 'Timeline' })

type Booking = OrgBookingsBookingResponse

const HOURS = Array.from({ length: 24 }, (_, i) => i)

const router = useRouter()
const { slug, isAdmin, timeZone, path } = useTenant()
const { df, tf } = useTenantFormatter()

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

const now = useNow({ interval: 60_000 })
const days = computed(() => rangeQuery.value)

// The window starts at the beginning of today where the organization is, so the "now" marker is always in view
const windowStart = computed(() => startOfDayIn(now.value, timeZone.value))
const windowEnd = computed(() => addDaysIn(windowStart.value, days.value, timeZone.value))
const totalWidth = computed(() => days.value * DAY_WIDTH)
const dayColumns = computed(() => dayStarts(windowStart.value, days.value, timeZone.value))

const { data: facilities, isPending: facilitiesIsPending } = useGetOrgFacilitiesBookable({ path: computed(() => ({ slug: slug.value })) })
const { data: bookings, isPending: bookingsIsPending, error } = useGetOrgBookings({
  path: computed(() => ({ slug: slug.value })),
  query: computed(() => ({ from: windowStart.value, to: windowEnd.value, mine: false })),
})

const facilityItems = computed(() => facilityMenuItems(facilities.value))
const selectedFacilities = computed({
  get: () => facilityQuery.value,
  set: (value: string[]) => { facilityQuery.value = value },
})

const sections = computed(() => layoutTimeline<Booking>({
  bookings: bookings.value ?? [],
  facilities: facilities.value ?? [],
  from: windowStart.value,
  days: days.value,
  now: now.value,
  timeZone: timeZone.value,
  only: selectedFacilities.value,
  onlyBooked: onlyBooked.value,
}))

const upcomingCount = computed(() => sections.value.reduce((sum, section) => sum + section.rows.reduce((rows, row) => rows + row.blocks.length, 0), 0))
const hasFilters = computed(() => selectedFacilities.value.length > 0 || onlyBooked.value)
const isPending = computed(() => bookingsIsPending.value || facilitiesIsPending.value)
const noFacilities = computed(() => facilities.value !== undefined && facilities.value.length === 0 && !(bookings.value?.length))

const nowPosition = computed(() => positionOf(now.value, windowStart.value, timeZone.value))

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

function toggleFacility(id: string) {
  selectedFacilities.value = selectedFacilities.value.includes(id)
    ? selectedFacilities.value.filter(f => f !== id)
    : [...selectedFacilities.value, id]
}

const nameOfFacility = (id: string) => facilities.value?.find(f => f.id === id)?.name ?? 'A facility that is gone'

function describe(booking: Booking) {
  const { startDateTime: start, endDateTime: end } = booking
  const sameDay = startOfDayIn(start, timeZone.value).getTime() === startOfDayIn(end, timeZone.value).getTime()
  return sameDay
    ? `${df.value.format(start)}, ${tf.value.format(start)} – ${tf.value.format(end)}`
    : `${df.value.format(start)}, ${tf.value.format(start)} – ${df.value.format(end)}, ${tf.value.format(end)}`
}

const isUnderway = (booking: Booking) => booking.startDateTime <= now.value

const contact = (booking: Booking) => [booking.contactName, booking.contactPhone && `(${booking.contactPhone})`].filter(Boolean).join(' ')

function open(booking: Booking) {
  router.push(path('bookings', booking.id))
}
</script>

<template>
  <AppPage
    title="Timeline"
    :count="isPending ? undefined : upcomingCount"
  >
    <template #actions>
      <Button as-child>
        <NuxtLink :to="path('book')">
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
        v-for="id in selectedFacilities"
        :key="id"
        variant="secondary"
        size="xs"
        :aria-label="`Remove ${nameOfFacility(id)} from the filter`"
        @click="toggleFacility(id); focusNext('#facility-filter')"
      >
        {{ nameOfFacility(id) }}
        <Icon name="lucide:x" />
      </Button>
    </div>

    <Alert
      v-if="error"
      variant="destructive"
    >
      <Icon name="lucide:circle-alert" />
      <AlertTitle>Couldn't load the bookings</AlertTitle>
      <AlertDescription>{{ getErrorReasons(error)[0] ?? 'Try fewer days, or try again.' }}</AlertDescription>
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
        <EmptyTitle v-if="noFacilities">
          {{ isAdmin ? 'There are no facilities yet.' : 'There are no facilities to book yet.' }}
        </EmptyTitle>
        <EmptyTitle v-else>
          No facilities to show.
        </EmptyTitle>
      </EmptyHeader>
      <EmptyContent v-if="hasFilters || (noFacilities && isAdmin)">
        <Button
          v-if="hasFilters"
          variant="outline"
          @click="clearFilters"
        >
          Clear filters
        </Button>
        <Button
          v-else
          as-child
        >
          <NuxtLink :to="path('admin', 'facilities')">Add facilities</NuxtLink>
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
            :key="row.facilityId"
            class="flex h-16 border-b border-border"
          >
            <button
              type="button"
              class="sticky left-0 z-10 w-40 shrink-0 truncate border-r-2 border-ink bg-card px-3 text-left text-sm font-semibold -outline-offset-2 hover:bg-accent"
              :title="selectedFacilities.includes(row.facilityId) ? 'Show all facilities' : `Only show ${row.name}`"
              @click="selectedFacilities = selectedFacilities.length === 1 && selectedFacilities[0] === row.facilityId ? [] : [row.facilityId]"
            >
              {{ row.name }}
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
                    :aria-label="`${row.name}: ${block.booking.title}, ${describe(block.booking)}${isUnderway(block.booking) ? ', underway' : ''}`"
                    @click="open(block.booking)"
                  >
                    <span class="line-clamp-2 px-1.5 leading-tight wrap-break-word">{{ block.booking.title }}</span>
                  </button>
                </TooltipTrigger>

                <TooltipContent class="space-y-0.5 py-2">
                  <p class="font-bold">
                    {{ block.booking.title }}
                  </p>
                  <p>{{ row.name }}</p>
                  <p>{{ describe(block.booking) }}</p>
                  <p v-if="block.booking.contactName">
                    {{ contact(block.booking) }}
                  </p>
                  <p class="opacity-80">
                    Booked by {{ block.booking.bookedBy.displayName }}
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
