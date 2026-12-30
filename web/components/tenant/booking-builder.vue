<script setup lang="ts">
import { CalendarDate, today, type DateValue } from '@internationalized/date'
import { useGetOrgBookings, useGetOrgFacilitiesBookable } from '~/api'
import { consecutiveRuns, findClashes, MAX_BATCH_SLOTS, planSlots, startOfDayIn, type Slot } from '~/lib/slots'

// Pick several facilities and days at once, and add the resulting slots to the booking list.
const open = defineModel<boolean>('open', { default: false })

const emit = defineEmits<{
  add: [slots: Slot[]]
}>()

const { slug, org, timeZone } = useTenant()
const { data: facilities } = useGetOrgFacilitiesBookable({ path: computed(() => ({ slug: slug.value })) })
const basket = useTenantBasket()
const now = useNow({ interval: 60_000 })

const selectedFacilities = ref<string[]>([])
// shallowRef keeps the DateValue class types intact for the calendar
const selectedDays = shallowRef<DateValue[]>([])
const daysLabel = useId()
const allDay = ref(true)
const from = ref('08:00')
const to = ref('12:00')
const split = ref(true)

const minDate = computed(() => today(timeZone.value))

const zone = computed(() => ({ timeZone: timeZone.value, slotMinutes: org.value?.slotMinutes ?? 30 }))
const days = computed(() => selectedDays.value.map(d => new CalendarDate(d.year, d.month, d.day)))
const hasConsecutiveDays = computed(() => consecutiveRuns(days.value).some(run => run.length > 1))
const timeError = computed(() => !allDay.value && to.value <= from.value ? 'End time must be after the start time.' : undefined)

// Clashes are looked for among the bookings of the days chosen, from the first to the last
const span = computed(() => {
  if (!days.value.length) {
    return undefined
  }

  const sorted = [...days.value].sort((a, b) => a.compare(b))
  return { from: startOfDayIn(sorted[0]!.toDate(timeZone.value), timeZone.value), to: startOfDayIn(sorted.at(-1)!.add({ days: 1 }).toDate(timeZone.value), timeZone.value) }
})
const spanIsShortEnough = computed(() => !!span.value && span.value.to.getTime() - span.value.from.getTime() <= 93 * 86_400_000)
const { data: bookings } = useGetOrgBookings({
  path: computed(() => ({ slug: slug.value })),
  query: computed(() => ({ from: span.value?.from, to: span.value?.to, mine: false })),
}, { query: { enabled: spanIsShortEnough } })

// A time on the wall, such as 09:00, as it is written: it is not a moment, so it is formatted as one in UTC, which changes nothing
const timeLabel = (value: string) => new Intl.DateTimeFormat('en-SG', { timeStyle: 'short', timeZone: 'UTC' }).format(new Date(`2000-01-01T${value}:00Z`))

const times = computed(() => {
  const step = zone.value.slotMinutes
  const count = Math.floor(24 * 60 / step)
  return Array.from({ length: count + 1 }, (_, i) => {
    const minutes = i * step
    const value = `${String(Math.floor(minutes / 60)).padStart(2, '0')}:${String(minutes % 60).padStart(2, '0')}`
    return { value, label: i === count ? 'Midnight (end of day)' : timeLabel(value) }
  })
})
const fromTimes = computed(() => times.value.slice(0, -1))
const toTimes = computed(() => times.value.slice(1))

const plan = computed(() => planSlots({
  facilityIds: selectedFacilities.value,
  days: days.value,
  allDay: allDay.value,
  from: from.value,
  to: to.value,
  split: split.value || !hasConsecutiveDays.value,
}, now.value, zone.value))

const preview = computed(() => timeError.value ? [] : plan.value.slots)
const clashes = computed(() => findClashes([...basket.slots.value, ...preview.value], bookings.value, now.value).slice(basket.slots.value.length))
const clashCount = computed(() => clashes.value.filter(Boolean).length)
const overLimit = computed(() => basket.slots.value.length + preview.value.length > MAX_BATCH_SLOTS)

function add() {
  emit('add', preview.value)
  open.value = false
  selectedDays.value = []
}

function close() {
  open.value = false
}
</script>

<template>
  <Sheet v-model:open="open">
    <SheetContent class="w-full gap-0 sm:max-w-lg">
      <SheetHeader class="gap-2 border-b-2 border-ink bg-card p-4 pe-14 sm:p-5 sm:pe-14">
        <SheetTitle class="type-title text-xl">
          Book multiple facilities or days
        </SheetTitle>
        <SheetDescription>Reserve multiple slots at once with a shared event name and point of contact.</SheetDescription>
      </SheetHeader>

      <div class="min-h-0 flex-1 space-y-6 overflow-y-auto p-4 sm:p-5">
        <AppField
          v-slot="{ control }"
          label="Facilities"
        >
          <AppPicker
            v-bind="control"
            v-model="selectedFacilities"
            :items="facilityMenuItems(facilities)"
            multiple
            placeholder="Choose facilities"
            icon="lucide:building-2"
            class="w-full"
          />
        </AppField>

        <Field :aria-labelledby="daysLabel">
          <div class="flex items-baseline justify-between gap-2">
            <FieldTitle
              :id="daysLabel"
              class="font-semibold"
            >
              Days
            </FieldTitle>
            <span
              v-if="selectedDays.length"
              class="text-sm text-muted-foreground tabular-nums"
            >{{ selectedDays.length }} selected</span>
          </div>
          <Calendar
            v-model="selectedDays"
            multiple
            :min-value="minDate"
            calendar-label="Days"
            class="border-2 border-ink bg-card"
          />
        </Field>

        <div class="space-y-5">
          <AppSwitchField
            v-model="allDay"
            label="All day"
            description="Midnight to midnight"
          />

          <div
            v-if="!allDay"
            class="grid grid-cols-2 items-start gap-4"
          >
            <AppField
              v-slot="{ control }"
              label="From"
            >
              <Select v-model="from">
                <SelectTrigger
                  v-bind="control"
                  :aria-invalid="!!timeError || undefined"
                  class="w-full tabular-nums"
                >
                  <SelectValue />
                </SelectTrigger>
                <SelectContent>
                  <SelectItem
                    v-for="time in fromTimes"
                    :key="time.value"
                    :value="time.value"
                  >
                    {{ time.label }}
                  </SelectItem>
                </SelectContent>
              </Select>
            </AppField>
            <AppField
              v-slot="{ control }"
              label="To"
              :error="timeError"
            >
              <Select v-model="to">
                <SelectTrigger
                  v-bind="control"
                  class="w-full tabular-nums"
                >
                  <SelectValue />
                </SelectTrigger>
                <SelectContent>
                  <SelectItem
                    v-for="time in toTimes"
                    :key="time.value"
                    :value="time.value"
                  >
                    {{ time.label }}
                  </SelectItem>
                </SelectContent>
              </Select>
            </AppField>
          </div>

          <AppSwitchField
            v-if="hasConsecutiveDays"
            v-model="split"
            label="Split multi-day bookings"
            :description="split
              ? 'Each day is booked separately.'
              : allDay
                ? 'Consecutive days are booked as one continuous booking.'
                : 'Consecutive days are booked as one continuous booking, from the start time on the first day to the end time on the last.'"
          />
        </div>

        <!-- What all of that comes to -->
        <section class="space-y-3">
          <div class="flex items-baseline justify-between gap-2">
            <h3 class="type-title">
              {{ preview.length }} {{ preview.length === 1 ? 'booking' : 'bookings' }}
            </h3>
            <span
              v-if="clashCount"
              class="text-sm font-semibold text-destructive"
            >{{ clashCount === 1 ? '1 conflicting slot' : `${clashCount} conflicting slots` }}</span>
          </div>

          <p
            v-if="!preview.length"
            class="hatched border-2 border-dashed border-muted-foreground px-4 py-6 text-center text-sm"
          >
            <span class="bg-background px-1.5 py-0.5 box-decoration-clone">Select at least one facility and date to preview slots.</span>
          </p>

          <TenantSlotList
            v-else
            :slots="preview"
            :facilities="facilities?.map(f => ({ id: f.id, name: f.name })) ?? []"
            :clashes="clashes"
            :offset="basket.slots.value.length"
            class="border-2 border-ink bg-card"
          />

          <p
            v-if="plan.skipped"
            class="text-sm text-muted-foreground"
          >
            {{ plan.skipped }} {{ plan.skipped === 1 ? 'past slot was' : 'past slots were' }} excluded.
          </p>

          <Alert
            v-if="overLimit"
            variant="warning"
          >
            <Icon name="lucide:triangle-alert" />
            <AlertTitle>You can book up to {{ MAX_BATCH_SLOTS }} slots per booking.</AlertTitle>
            <AlertDescription v-if="basket.slots.value.length">
              You already have {{ basket.slots.value.length }} selected in your list.
            </AlertDescription>
          </Alert>
        </section>
      </div>

      <SheetFooter class="flex-row gap-3 border-t-2 border-ink bg-card pe-5 pb-5 sm:px-5">
        <Button
          class="flex-1"
          :disabled="!preview.length || overLimit"
          @click="add"
        >
          <Icon name="lucide:list-plus" />
          {{ preview.length ? `Add ${preview.length} to list` : 'Add to list' }}
        </Button>
        <Button
          variant="ghost"
          @click="close"
        >
          Cancel
        </Button>
      </SheetFooter>
    </SheetContent>
  </Sheet>
</template>
