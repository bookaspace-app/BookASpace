<script setup lang="ts">
import type { DateValue } from '@internationalized/date'
import { toast } from 'vue-sonner'
import type { PageTab } from '~/components/app/tabs.vue'
import { MAX_BATCH_SLOTS, type BasketSlot, type Slot } from '~/lib/slots'
import { layoutTimeline, takenAt, type ScheduleEntry, type TimelineFacility } from '~/lib/timeline'

// What is booked in every facility over a day or more, and picking a time that is free from it. Whose bookings they are is the page's.
const props = defineProps<{
  tabs: PageTab[]
  /** Where a time is picked with a calendar */
  bookPath: string
  bookings: ScheduleEntry[]
  facilities: TimelineFacility[]
  timeZone: string
  slotMinutes: number
  /** What is in the list to be booked */
  queued: BasketSlot[]
  loading: boolean
  error?: unknown
  /** What to say when there are no facilities */
  empty: string
}>()

const emit = defineEmits<{
  /** A time is to go in the list */
  add: [slot: Slot]
  /** The list is to be booked */
  next: []
}>()

const { now, days, today, firstDay, from, isToday } = useTimelineWindow(() => props.timeZone)
const { weekday } = useScheduleFormatter(() => props.timeZone)

const lastDay = computed(() => firstDay.value.add({ days: days.value - 1 }).toDate(props.timeZone))
const windowName = computed(() => days.value === 1
  ? weekday.value.format(from.value)
  : `${weekday.value.format(from.value)} – ${weekday.value.format(lastDay.value)}`)

const choosingDay = ref(false)
function goTo(day: DateValue | undefined) {
  choosingDay.value = false
  if (day) firstDay.value = firstDay.value.set({ year: day.year, month: day.month, day: day.day })
}

const board = useTemplateRef<{ scrollToNow: () => void }>('board')
function goToNow() {
  firstDay.value = today.value
  board.value?.scrollToNow()
}

// Filters. The facilities are in the address, so that a timeline of some of them can be bookmarked or shared.
const chosen = useRouteQuery<string | string[] | null | undefined, string[]>('facility', [], {
  transform: {
    get: value => (Array.isArray(value) ? value : value ? [value] : []),
    set: value => value,
  },
})
const onlyBooked = ref(false)
const facilityItems = computed(() => facilityMenuItems(props.facilities))
const hasFilters = computed(() => chosen.value.length > 0 || onlyBooked.value)

function clearFilters() {
  focusNext('#facility-filter')
  chosen.value = []
  onlyBooked.value = false
}

const sections = computed(() => layoutTimeline({ ...props, from: from.value, days: days.value, now: now.value, only: chosen.value, onlyBooked: onlyBooked.value }))
const count = computed(() => sections.value.flatMap(section => section.rows).reduce((sum, row) => sum + row.blocks.length, 0))
const noFacilities = computed(() => !props.facilities.length && !props.bookings.length)

const { width } = useElementSize(useTemplateRef<HTMLElement>('frame'))

const picked = shallowRef<Slot>()
const pickedName = computed(() => props.facilities.find(f => f.id === picked.value?.facilityId)?.name)

/** Whether there was room for it in the list, or nothing to put there */
function addToList() {
  if (picked.value) {
    if (props.queued.length >= MAX_BATCH_SLOTS) {
      toast.error(`You can book up to ${MAX_BATCH_SLOTS} slots at a time`)
      return false
    }
    emit('add', picked.value)
    picked.value = undefined
  }
  return true
}

function goOn() {
  if (addToList()) emit('next')
}
</script>

<template>
  <AppPage
    :tabs="tabs"
    :count="loading ? undefined : count"
  >
    <!-- The menu has it too, but that is put away on a phone -->
    <template #actions>
      <Button
        as-child
        class="md:hidden"
      >
        <NuxtLink :to="bookPath">Book</NuxtLink>
      </Button>
    </template>

    <template #tools>
      <div class="flex">
        <Button
          variant="secondary"
          size="icon"
          aria-label="Earlier"
          :disabled="isToday"
          @click="firstDay = firstDay.subtract({ days: days })"
        >
          <Icon name="lucide:chevron-left" />
        </Button>
        <Popover v-model:open="choosingDay">
          <PopoverTrigger as-child>
            <Button
              variant="secondary"
              class="border-x-0 tabular-nums"
              :aria-label="`${windowName}: choose a day`"
            >
              {{ windowName }}
            </Button>
          </PopoverTrigger>
          <PopoverContent
            align="start"
            class="w-auto p-0"
          >
            <Calendar
              :model-value="firstDay"
              :min-value="today"
              calendar-label="Day"
              @update:model-value="goTo($event as DateValue | undefined)"
            />
          </PopoverContent>
        </Popover>
        <Button
          variant="secondary"
          size="icon"
          aria-label="Later"
          @click="firstDay = firstDay.add({ days: days })"
        >
          <Icon name="lucide:chevron-right" />
        </Button>
      </div>
      <Button
        variant="ghost"
        @click="goToNow"
      >
        Today
      </Button>

      <Select v-model="days">
        <SelectTrigger
          aria-label="Days to show"
          class="w-28"
        >
          <SelectValue />
        </SelectTrigger>
        <SelectContent>
          <SelectItem
            v-for="length in TIMELINE_DAYS"
            :key="length"
            :value="length"
          >
            {{ length }} {{ length === 1 ? 'day' : 'days' }}
          </SelectItem>
        </SelectContent>
      </Select>

      <AppPicker
        id="facility-filter"
        v-model="chosen"
        :items="facilityItems"
        multiple
        icon="lucide:building-2"
        placeholder="All facilities"
        aria-label="Filter by facility"
        class="min-w-36 flex-1 @5xl:max-w-56"
      />

      <AppSwitchField
        v-model="onlyBooked"
        label="Only with bookings"
        class="max-sm:hidden"
      />

      <Button
        v-if="hasFilters"
        variant="ghost"
        size="icon"
        aria-label="Clear filters"
        @click="clearFilters"
      >
        <Icon name="lucide:funnel-x" />
      </Button>
    </template>

    <Alert
      v-if="error"
      variant="destructive"
    >
      <Icon name="lucide:circle-alert" />
      <AlertTitle>Couldn't load bookings</AlertTitle>
      <AlertDescription>{{ getErrorReasons(error)[0] ?? 'Show fewer days, or try again in a moment.' }}</AlertDescription>
    </Alert>

    <!-- Measured, to fit a day into -->
    <div
      ref="frame"
      class="bleed -mb-4 h-0"
    />

    <div
      v-if="loading"
      class="flex flex-1 items-center justify-center"
    >
      <Spinner class="size-6" />
    </div>

    <Empty v-else-if="!sections.length">
      <EmptyHeader>
        <EmptyMedia variant="icon">
          <Icon name="lucide:calendar-x" />
        </EmptyMedia>
        <EmptyTitle>{{ noFacilities ? empty : 'No facilities match your filters' }}</EmptyTitle>
      </EmptyHeader>
      <EmptyContent v-if="hasFilters || (noFacilities && $slots.empty)">
        <Button
          v-if="hasFilters"
          variant="outline"
          @click="clearFilters"
        >
          Clear filters
        </Button>
        <slot
          v-else
          name="empty"
        />
      </EmptyContent>
    </Empty>

    <!-- As tall as its rows, up to the height of the page -->
    <ScheduleBoard
      v-else
      ref="board"
      v-model:picked="picked"
      v-model:chosen="chosen"
      v-bind="{ bookings, facilities, from, days, now, timeZone, slotMinutes, queued, onlyBooked, width }"
    />

    <div
      v-if="sections.length && !loading"
      class="flex flex-wrap items-center justify-between gap-x-6 gap-y-2 text-sm"
    >
      <p class="font-medium">
        Press a free time to pick it<span class="pointer-coarse:hidden">, or drag to pick a longer one</span>.
      </p>
      <ScheduleLegend />
    </div>

    <SchedulePickBar
      v-model="picked"
      :facility-name="pickedName"
      :bookings="picked ? takenAt(picked.facilityId, bookings, queued) : []"
      :now="now"
      :time-zone="timeZone"
      :slot-minutes="slotMinutes"
      :listed="queued.length"
      class="mt-auto"
      @add="addToList"
      @next="goOn"
    />
  </AppPage>
</template>
