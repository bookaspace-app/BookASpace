<script setup lang="ts">
import { getLocalTimeZone, today, type DateValue } from '@internationalized/date'
import { useGetBooking, useGetFacility } from '~/api'
import type { NewBookingSlot } from '~/composables/booking-slots'

// Pick several facilities and days at once, and add the resulting slots to the booking list.
const open = defineModel<boolean>('open', { default: false })

const emit = defineEmits<{
  add: [slots: NewBookingSlot[]]
}>()

const { data: facilities } = useGetFacility()
const { data: bookings } = useGetBooking()
const basket = useBookingBasket()
const { tf } = useFormatter()

const selectedFacilities = ref<string[]>([])
// shallowRef keeps the DateValue class types intact for Calendar
const selectedDays = shallowRef<DateValue[]>([])
const allDay = ref(true)
const from = ref('08:00')
const to = ref('12:00')
const split = ref(true)

const minDate = today(getLocalTimeZone())

const facilityItems = computed(() => {
  const groups = new Map<string, string[]>()
  for (const facility of facilities.value ?? []) {
    if (!facility.name) continue
    const group = facility.category ?? 'Other'
    groups.set(group, [...(groups.get(group) ?? []), facility.name])
  }
  return [...groups].map(([label, names]) => ({ label, options: names.map(name => ({ label: name, value: name })) }))
})

const times = Array.from({ length: 49 }, (_, i) => {
  const hours = String(Math.floor(i / 2)).padStart(2, '0')
  const minutes = i % 2 ? '30' : '00'
  const value = `${hours}:${minutes}`
  const date = new Date(2000, 0, 1, Math.floor(i / 2), i % 2 ? 30 : 0)
  return { value, label: i === 48 ? 'Midnight (end of day)' : tf.format(date) }
})
const fromTimes = times.slice(0, 48)
const toTimes = times.slice(1)

const days = computed(() => selectedDays.value.map(d => d.toDate(getLocalTimeZone())))
const hasConsecutiveDays = computed(() => consecutiveRuns(days.value).some(run => run.length > 1))
const timeError = computed(() => !allDay.value && to.value <= from.value ? 'End time must be after the start time.' : undefined)

const plan = computed(() => planSlots({
  facilities: selectedFacilities.value,
  days: days.value,
  allDay: allDay.value,
  from: from.value,
  to: to.value,
  split: split.value || !hasConsecutiveDays.value,
}))

const preview = computed(() => timeError.value ? [] : plan.value.slots)
const clashes = computed(() => findClashes([...basket.slots.value, ...preview.value], bookings.value).slice(basket.slots.value.length))
const clashCount = computed(() => clashes.value.filter(Boolean).length)
const overLimit = computed(() => basket.slots.value.length + preview.value.length > MAX_BATCH_SLOTS)

function add() {
  emit('add', preview.value)
  open.value = false
  selectedDays.value = []
}
</script>

<template>
  <Sheet v-model:open="open">
    <SheetContent class="w-full gap-0 sm:max-w-lg">
      <SheetHeader class="border-b-2 border-ink bg-card pe-12 sm:px-6">
        <SheetTitle class="type-title text-xl">
          Book multiple facilities or days
        </SheetTitle>
        <SheetDescription>Reserve multiple slots at once with a shared event name and point of contact.</SheetDescription>
      </SheetHeader>

      <div class="min-h-0 flex-1 space-y-6 overflow-y-auto p-4 sm:p-6">
        <AppField
          v-slot="{ control }"
          label="Facilities"
        >
          <AppPicker
            v-bind="control"
            v-model="selectedFacilities"
            :items="facilityItems"
            multiple
            placeholder="Choose facilities"
            icon="lucide:building-2"
          />
        </AppField>

        <fieldset>
          <legend class="mb-2 flex w-full items-baseline justify-between gap-3 text-sm font-semibold">
            Days
            <span
              v-if="selectedDays.length"
              class="font-normal tabular-nums"
            >{{ selectedDays.length }} selected</span>
          </legend>
          <Calendar
            v-model="selectedDays"
            multiple
            :min-value="minDate"
            class="border-2 border-ink bg-card"
          />
        </fieldset>

        <div class="space-y-5">
          <AppSwitchField
            v-model="allDay"
            label="All day"
            description="Midnight to midnight"
          />

          <div
            v-if="!allDay"
            class="grid grid-cols-2 gap-3"
          >
            <AppField
              v-slot="{ control }"
              label="From"
            >
              <Select v-model="from">
                <SelectTrigger
                  v-bind="control"
                  :aria-invalid="timeError ? true : undefined"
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

        <section class="space-y-2 border-t-2 border-ink pt-5">
          <div class="flex items-baseline justify-between gap-3">
            <h3 class="type-title">
              {{ preview.length }} {{ preview.length === 1 ? 'booking' : 'bookings' }}
            </h3>
            <span
              v-if="clashCount"
              class="text-sm font-medium text-destructive"
            >{{ clashCount === 1 ? '1 conflicting slot' : `${clashCount} conflicting slots` }}</span>
          </div>

          <p
            v-if="!preview.length"
            class="text-sm text-muted-foreground"
          >
            Select at least one facility and date to preview slots.
          </p>

          <BookingSlotList
            v-else
            :slots="preview"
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
        </section>
      </div>

      <SheetFooter class="gap-3 border-t-2 border-ink bg-card sm:px-6">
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
        <div class="flex gap-3 pb-1">
          <Button
            :disabled="!preview.length || overLimit"
            @click="add"
          >
            <Icon name="lucide:list-plus" />
            {{ preview.length ? `Add ${preview.length} to list` : 'Add to list' }}
          </Button>
          <Button
            variant="ghost"
            @click="open = false"
          >
            Cancel
          </Button>
        </div>
      </SheetFooter>
    </SheetContent>
  </Sheet>
</template>
