<script setup lang="ts">
import { toCalendarDate, type CalendarDate, type DateValue } from '@internationalized/date'
import { toast } from 'vue-sonner'
import type { PageTab } from '~/components/app/tabs.vue'
import { MAX_BATCH_SLOTS, type BasketSlot, type Slot } from '~/lib/slots'
import { takenAt, type ScheduleEntry, type Span, type TimelineFacility } from '~/lib/timeline'

// What is booked in every facility, as far back and ahead as it is scrolled, and picking a time that is free from it. Whose bookings they are is the page's.
const props = defineProps<{
  tabs: PageTab[]
  /** Where a time is picked with a calendar */
  bookPath: string
  bookings: ScheduleEntry[]
  /** When it isn't known yet what is booked */
  unknown: Span[]
  facilities: TimelineFacility[]
  timeZone: string
  slotMinutes: number
  /** What is in the list to be booked */
  queued: BasketSlot[]
  loading: boolean
  error?: unknown
  /** What to say when there are no facilities, if it isn't said already */
  empty?: string
}>()

const emit = defineEmits<{
  /** A time is to go in the list */
  add: [slot: Slot]
  /** The list is to be booked */
  next: []
}>()

const picked = defineModel<Slot | undefined>('picked')
const pickedName = computed(() => props.facilities.find(f => f.id === picked.value?.facilityId)?.name)

const { now, days, today, firstDay } = useTimelineWindow(() => props.timeZone)
const { weekday, weekdayOfYear } = useScheduleFormatter(() => props.timeZone)
const dayName = computed(() => (firstDay.value.year === today.value.year ? weekday : weekdayOfYear).value.format(firstDay.value.toDate(props.timeZone)))

const board = useTemplateRef<{ goTo: (day: CalendarDate) => void, isFar: boolean }>('board')
const choosingDay = ref(false)
function goTo(day: DateValue | undefined) {
  choosingDay.value = false
  if (!day) return
  firstDay.value = toCalendarDate(day)
  // By itself too, for when it is the day that is on show, and has been scrolled along
  board.value?.goTo(firstDay.value)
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

const nothing = computed(() => {
  if (!props.facilities.length) return props.empty
  return onlyBooked.value ? 'Nothing is booked on these days' : 'No facilities match your filters'
})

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
  <AppPage :tabs="tabs">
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
          @click="goTo(firstDay.subtract({ days }))"
        >
          <Icon name="lucide:chevron-left" />
        </Button>
        <Popover v-model:open="choosingDay">
          <PopoverTrigger as-child>
            <Button
              variant="secondary"
              class="min-w-32 border-x-0 tabular-nums"
              :aria-label="`${dayName}: choose a day`"
            >
              {{ dayName }}
            </Button>
          </PopoverTrigger>
          <PopoverContent
            align="start"
            class="w-auto p-0"
          >
            <Calendar
              :model-value="firstDay"
              calendar-label="Day"
              @update:model-value="goTo($event as DateValue | undefined)"
            />
          </PopoverContent>
        </Popover>
        <Button
          variant="secondary"
          size="icon"
          aria-label="Later"
          @click="goTo(firstDay.add({ days }))"
        >
          <Icon name="lucide:chevron-right" />
        </Button>
      </div>
      <Button
        variant="ghost"
        @click="goTo(today)"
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

    <slot name="top" />

    <Alert
      v-if="error"
      variant="destructive"
    >
      <Icon name="lucide:circle-alert" />
      <AlertTitle>Couldn't load bookings</AlertTitle>
      <AlertDescription>{{ getErrorReasons(error)[0] ?? 'Try again in a moment.' }}</AlertDescription>
    </Alert>

    <div
      v-if="loading"
      class="flex flex-1 items-center justify-center"
    >
      <Spinner class="size-6" />
    </div>

    <ScheduleBoard
      v-else
      ref="board"
      v-model:picked="picked"
      v-model:chosen="chosen"
      v-model:day="firstDay"
      v-model:days="days"
      v-bind="{ bookings, unknown, facilities, now, timeZone, slotMinutes, queued, onlyBooked }"
    >
      <template #empty>
        <Empty v-if="nothing">
          <EmptyHeader>
            <EmptyMedia variant="icon">
              <Icon name="lucide:calendar-x" />
            </EmptyMedia>
            <EmptyTitle>{{ nothing }}</EmptyTitle>
          </EmptyHeader>
          <EmptyContent v-if="facilities.length || $slots.empty">
            <Button
              v-if="facilities.length"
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
      </template>
    </ScheduleBoard>

    <div
      v-if="facilities.length && !loading"
      class="flex flex-wrap items-center justify-between gap-x-6 gap-y-2 text-sm"
    >
      <p class="font-medium">
        <template v-if="board?.isFar">
          Press a day to look closer and pick a time.
        </template>
        <template v-else>
          Press a free time to pick it<span class="pointer-coarse:hidden">, or drag to pick a longer one</span>.
        </template>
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
