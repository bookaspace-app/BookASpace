<script setup lang="ts">
import { getLocalTimeZone, today, type DateValue } from '@internationalized/date'
import { useGetBooking, useGetFacility } from '~/api'
import { dayOf } from '~/lib/slots'

definePageMeta({
  layout: 'app',
})

const router = useRouter()
const { df } = useFormatter()
const timeZone = getLocalTimeZone()

const { data: facilities } = useGetFacility()
const { data: bookings, isPending, error } = useGetBooking()
const now = useNow({ interval: 60_000 })

// Keyboard shortcuts: alt+n for a new booking, / to focus the keyword search
const activeElement = useActiveElement()
const notUsingInput = computed(() => {
  const el = activeElement.value
  return !(el?.tagName === 'INPUT' || el?.tagName === 'TEXTAREA' || el?.isContentEditable)
})

const keys = useMagicKeys({
  passive: false,
  onEventFired(e) {
    if (e.key === '/' && e.type === 'keydown' && notUsingInput.value) {
      e.preventDefault()
    }
  },
})

const keywordSearch = useTemplateRef('keywordSearch')

whenever(() => !!keys['Alt_KeyN']?.value, async () => {
  await router.push('/booking/new')
})

whenever(() => !!keys['slash']?.value && notUsingInput.value, () => {
  keywordSearch.value?.$el.focus()
})

// Filters
const globalFilter = ref('')
const facilityFilter = ref<string[]>([])
const startDateFilter = shallowRef<DateValue>()
const when = useRouteQuery<'upcoming' | 'past'>('when', 'upcoming')
const whenOptions = [
  { label: 'Upcoming', value: 'upcoming' as const },
  { label: 'Past', value: 'past' as const },
]

const facilityOptions = computed(() => facilities.value?.map(f => f.name).filter((n): n is string => !!n) ?? [])
const hasFilters = computed(() => !!globalFilter.value || facilityFilter.value.length > 0 || !!startDateFilter.value)

function clearFilters() {
  globalFilter.value = ''
  facilityFilter.value = []
  startDateFilter.value = undefined
}

const all = useLegacyEntries(bookings)
const rows = computed(() => {
  const words = globalFilter.value.trim().toLowerCase()
  const past = when.value === 'past'
  const day = startDateFilter.value
  return all.value
    .filter(b => day ? dayOf(b.startDateTime, timeZone).compare(day) === 0 : (b.endDateTime <= now.value) === past)
    .filter(b => !facilityFilter.value.length || facilityFilter.value.includes(b.facilityId))
    .filter(b => !words || [b.id, b.title, b.facilityName, b.contact].some(v => (v ?? '').toLowerCase().includes(words)))
    .sort((a, b) => (a.startDateTime.getTime() - b.startDateTime.getTime()) * (past ? -1 : 1))
})

const empty = computed(() => {
  if (hasFilters.value) return 'No bookings match your filters'
  return when.value === 'past' ? 'No past bookings' : 'No upcoming bookings'
})
</script>

<template>
  <AppPage
    :tabs="legacyBookingPages"
    :count="bookings && rows.length"
  >
    <!-- The menu has it too, but that is put away on a phone -->
    <template #actions>
      <Button
        as-child
        class="md:hidden"
      >
        <NuxtLink to="/booking/new">Book</NuxtLink>
      </Button>
    </template>

    <template #tools>
      <AppSegments
        v-if="!startDateFilter"
        v-model="when"
        :options="whenOptions"
        label="When"
      />

      <div class="relative min-w-40 flex-1 @5xl:max-w-64">
        <Icon
          name="lucide:search"
          class="pointer-events-none absolute top-1/2 left-3 size-4 -translate-y-1/2"
        />
        <Input
          ref="keywordSearch"
          v-model="globalFilter"
          placeholder="Keyword search"
          aria-label="Keyword search"
          class="pl-9 sm:pr-10"
        />
        <Kbd class="absolute top-1/2 right-3 -translate-y-1/2 max-sm:hidden">
          /
        </Kbd>
      </div>

      <AppPicker
        v-model="facilityFilter"
        :items="facilityOptions"
        multiple
        icon="lucide:building-2"
        placeholder="Any facility"
        aria-label="Filter by facility"
        class="min-w-36 flex-1 @5xl:max-w-52"
      />

      <Popover v-slot="{ close }">
        <PopoverTrigger as-child>
          <Button
            variant="secondary"
            class="font-normal"
            aria-label="Filter by start date"
          >
            <Icon name="lucide:calendar" />
            {{ startDateFilter ? df.format(startDateFilter.toDate(getLocalTimeZone())) : 'Any date' }}
          </Button>
        </PopoverTrigger>
        <PopoverContent
          align="start"
          class="w-auto p-0"
        >
          <Calendar
            v-model="startDateFilter"
            initial-focus
            @update:model-value="close"
          />
          <div class="flex justify-between gap-2 border-t border-border p-2">
            <Button
              variant="ghost"
              size="sm"
              @click="startDateFilter = today(getLocalTimeZone()); close()"
            >
              Today
            </Button>
            <Button
              variant="ghost"
              size="sm"
              :disabled="!startDateFilter"
              @click="startDateFilter = undefined; close()"
            >
              Clear
            </Button>
          </div>
        </PopoverContent>
      </Popover>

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
      <AlertDescription>{{ getErrorReasons(error)[0] ?? 'Try again in a moment.' }}</AlertDescription>
    </Alert>

    <ScheduleAgenda
      :bookings="rows"
      :now="now"
      :time-zone="timeZone"
      :loading="isPending"
      :empty="empty"
    />
  </AppPage>
</template>
