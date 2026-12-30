<script setup lang="ts">
import { DateFormatter } from '@internationalized/date'
import { VueCal } from 'vue-cal'
import 'vue-cal/style'
import { toast } from 'vue-sonner'
import { useGetBooking, useGetFacility } from '~/api'
import type { NewBookingSlot, SlotClash } from '~/composables/booking-slots'

definePageMeta({
  layout: 'app',
})

const today = new Date()
today.setHours(today.getHours(), 0, 0, 0)

const tomorrow = new Date(today)
tomorrow.setDate(today.getDate() + 1)

const router = useRouter()
const colorMode = useColorMode()
const { df, tf } = useFormatter()
const basket = useBookingBasket()

const selection = ref<NewBookingSlot>()
const helpVisible = ref(false)
const helpMaximized = ref(false)
const builderOpen = ref(false)
const calendar = useTemplateRef<HTMLElement>('calendar')
const calendarReady = ref(false)

const { data: help } = await useLazyAsyncData(() => queryCollection('content').path('/help').first())
const { data: facilities, isPending: facilitiesIsPending } = useGetFacility()
const { data: bookings, isPending: bookingsIsPending } = useGetBooking()

const facilityTypes = computed(() => {
  if (facilitiesIsPending.value) {
    return []
  }

  return facilities.value?.map(f => f.category).filter((v, i, a): v is string => !!v && a.indexOf(v) === i)
})

// Whoever went through the walkthrough this page had before isn't shown the new one unasked: they get help if they look stuck instead
const sawOldTour = useLocalStorage<boolean>('new-index-onboarded', false)

const facilityType = useRouteQuery<string>('facility-type')
const startDate = useRouteQuery('start-date')
const view = useRouteQuery<string>('view', 'day')
// Where the calendar opens. From then on it goes from day to day by itself, and says where it is in `onViewChange`.
const openOn = new Date(startDate.value ? String(startDate.value) : today)

const facilitiesUnderFacilityType = computed(() => {
  if (facilitiesIsPending.value) {
    return []
  }

  return facilities.value?.filter(n => n.category === facilityType.value)
})

const bookingsUnderFacilityType = computed(() => {
  if (bookingsIsPending.value) {
    return []
  }

  return bookings.value?.filter(n => facilitiesUnderFacilityType.value?.some(nn => nn.name == n.facilityName))
})

function scheduleOf(facilityName: string) {
  return (facilitiesUnderFacilityType.value?.findIndex(n => n.name === facilityName) ?? -1) + 1
}

const calOptions = computed(() => {
  const events = []

  for (const booking of bookingsUnderFacilityType.value ?? []) {
    events.push({
      id: booking?.id,
      start: booking.startDateTime,
      end: booking.endDateTime,
      schedule: scheduleOf(booking.facilityName ?? ''),
      class: 'solid',
      title: [booking.user?.teamName, booking.title].filter(Boolean).join(' / '),
      notes: [booking.contactName, booking.contactPhone, booking.description].filter(Boolean),
      draggable: false,
      resizable: false,
      deletable: false,
    })
  }

  // Slots already added to the list
  for (const slot of basket.slots.value) {
    const schedule = scheduleOf(slot.facilityName)
    if (!schedule) continue
    events.push({
      id: `basket-${slot.id}`,
      start: slot.start,
      end: slot.end,
      schedule,
      title: 'In your list',
      class: 'queued-booking',
      draggable: false,
      resizable: false,
      deletable: false,
    })
  }

  // The slot being picked, kept here rather than inside vue-cal so it survives data refreshes
  if (selection.value && scheduleOf(selection.value.facilityName)) {
    events.push({
      id: 'new-booking',
      start: new Date(selection.value.start),
      end: new Date(selection.value.end),
      schedule: scheduleOf(selection.value.facilityName),
      title: 'New booking',
      class: 'solid solid-primary new-booking',
      draggable: true,
      resizable: true,
      deletable: false,
    })
  }

  return {
    view: view.value,
    views: ['day', 'week'],
    viewDate: openOn,
    snapToInterval: 30,
    eventCreateMinDrag: 20,
    timeStep: 30,
    editableEvents: true,
    minDate: today,
    dark: colorMode.value === 'dark',
    schedules: facilities.value?.filter(n => n.category === facilityType.value).map(name => ({ label: name.name })),
    events,
    onReady,
    onEventCreate,
    onEventResizeEnd,
    onEventDrop,
    style: 'flex: 1',
  }
})

const dayFormat = new DateFormatter('en-SG', { day: 'numeric', month: 'short' })
const weekdayFormat = new DateFormatter('en-SG', { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' })
const timesOf = (event: { start: Date, end: Date }) => `${tf.format(event.start)} – ${tf.format(event.end)}`

const basketClashes = computed(() => findClashes(basket.slots.value, bookings.value))
const basketClashCount = computed(() => basketClashes.value.filter(Boolean).length)

const clashMessages: Record<SlotClash['kind'], string> = {
  past: 'This time has already passed',
  existing: 'Conflicts with an existing booking',
  selection: 'Overlaps a slot in your list',
}

const selectionSummary = computed(() => {
  if (!selection.value) return undefined

  const clash = findClashes([...basket.slots.value, selection.value], bookings.value).at(-1)
  return {
    facilityName: selection.value.facilityName,
    ...describeSlot(selection.value, df, tf),
    clash: clash && clashMessages[clash.kind],
  }
})

const selectionIsWholeDay = computed(() => {
  if (!selection.value) return false
  const whole = wholeDay(selection.value.start)
  return whole.start.getTime() === selection.value.start.getTime() && whole.end.getTime() === selection.value.end.getTime()
})

// The walkthrough, the first time and when asked for, and help for whoever looks stuck picking a time
const bookingHelp = useBookingHelp(calendar, {
  selection,
  ready: computed(() => calendarReady.value && !!facilities.value?.length),
  empty: computed(() => !selection.value && !basket.slots.value.length),
  firstVisit: computed(() => !sawOldTour.value),
})

function pickFromList() {
  bookingHelp.dismiss()
  builderOpen.value = true
}

const slotCount = computed(() => basket.slots.value.length + (selection.value ? 1 : 0))
const continueLabel = computed(() => basket.slots.value.length
  ? `Continue with ${slotCount.value} ${slotCount.value === 1 ? 'slot' : 'slots'}`
  : 'Confirm selection')

whenever(facilityTypes, (f) => {
  if (!facilityType.value && f[0]) {
    facilityType.value = f[0]
  }
}, { immediate: true })

watch(facilityType, () => {
  selection.value = undefined
})

function onReady({ view }: { view: { scrollToCurrentTime: () => void } }) {
  view.scrollToCurrentTime()
  calendarReady.value = true
}

// An hour is 80px tall: what is over once its name and time are in it is for the notes, a line each
function notesThatFit({ start, end, notes }: { start: Date, end: Date, notes: string[] }) {
  const height = (end.getTime() - start.getTime()) / 3_600_000 * 80
  return notes.slice(0, Math.max(0, Math.floor((height - 72) / 15)))
}

// Half an hour has room for one line, above the bar it is resized by
function isShort({ start, end }: { start: Date, end: Date }) {
  return end.getTime() - start.getTime() <= 30 * 60 * 1000
}

// Along the top, as what is pressed next is along the bottom
const notice = { duration: 3000, position: 'top-center' } as const

function selectWholeDay() {
  if (!selection.value) return

  const { start, end } = wholeDay(selection.value.start)
  if (end <= start) {
    toast.warning('Cannot select full day', { description: 'This day has already ended. Please select a future date to book the entire day.', ...notice })
    return
  }

  selection.value = { facilityName: selection.value.facilityName, start, end }
}

function hasRoomFor(count: number) {
  if (basket.slots.value.length + count <= MAX_BATCH_SLOTS) return true

  toast.warning(`You can book up to ${MAX_BATCH_SLOTS} slots at a time.`, notice)
  return false
}

function addSelectionToList() {
  if (!selection.value || !hasRoomFor(1)) return

  basket.add([selection.value])
  selection.value = undefined
}

function onBuilderAdd(slots: NewBookingSlot[]) {
  if (!hasRoomFor(slots.length)) return

  basket.add(slots)
  toast.success(`Added ${slots.length} ${slots.length === 1 ? 'slot' : 'slots'} to your list`, notice)
}

function removeFromList(index: number) {
  const slot = basket.slots.value[index]
  if (slot) basket.remove([slot.id])
}

function removeClashing() {
  basket.remove(basket.slots.value.filter((_, i) => basketClashes.value[i]).map(s => s.id))
}

function confirmSelection() {
  const slots = [...basket.slots.value, ...(selection.value ? [selection.value] : [])]
  if (!slots.length) {
    return
  }

  // A single slot goes straight to the confirm page, as before
  if (!basket.slots.value.length && selection.value) {
    router.push({
      path: '/booking/new/confirm',
      query: {
        ['start-date']: selection.value.start.toISOString(),
        ['end-date']: selection.value.end.toISOString(),
        ['facility-name']: selection.value.facilityName,
        ['original-query']: window.location.search,
      },
    })
    return
  }

  if (selection.value) {
    if (!hasRoomFor(1)) return
    basket.add([selection.value])
    selection.value = undefined
  }

  router.push({
    path: '/booking/new/confirm',
    query: { ['original-query']: window.location.search },
  })
}

/** What vue-cal says of an event on it, of which this is what is used here */
interface CalendarEvent {
  id?: string
  start: Date
  end: Date
  schedule: number
}

function facilityOf(event: { schedule: number }) {
  const facilityName = facilitiesUnderFacilityType.value?.[event.schedule - 1]?.name
  if (!facilityName) {
    throw new Error('Invalid facility name')
  }
  return facilityName
}

async function onEventResizeEnd({ event, ...rest }: { event: CalendarEvent, overlaps: unknown[] }) {
  if (rest.overlaps.length) {
    return false
  }

  selection.value = { start: new Date(event.start), end: new Date(event.end), facilityName: facilityOf(event) }
  return true
}

async function onEventDrop({ event, ...rest }: { event: CalendarEvent, overlaps: unknown[] }) {
  if (rest.overlaps.length) {
    return false
  }

  selection.value = { start: new Date(event.start), end: new Date(event.end), facilityName: facilityOf(event) }
  return true
}

async function onEventCreate({ event, resolve }: { event: CalendarEvent, resolve: (keep: boolean) => void }) {
  selection.value = { start: new Date(event.start), end: new Date(event.end), facilityName: facilityOf(event) }

  // The selection is rendered from `calOptions.events`, so don't let vue-cal keep its own copy
  resolve(false)
}

async function eventDoubleClick({ event }: { event: CalendarEvent }) {
  if (event.id === 'new-booking' || String(event.id).startsWith('basket-')) {
    return
  }

  await router.push(`/booking/${event.id}`)
}

// Which of vue-cal's Day and Week is on is only a class on it
async function markView() {
  await nextTick()
  for (const button of document.querySelectorAll('#booking-calendar .vuecal__view-button')) {
    button.setAttribute('aria-pressed', String(button.classList.contains('vuecal__view-button--active')))
  }
}

function onViewChange({ start, id }: { start: Date, id: string }) {
  markView()
  startDate.value = new Date(start).toISOString()
  view.value = id
  selection.value = undefined
}
</script>

<template>
  <AppPage>
    <template #title>
      <AppBreadcrumb
        :items="[
          { label: 'Bookings', to: '/booking' },
          { label: 'New' },
        ]"
      />
    </template>

    <template #actions>
      <div class="flex items-center">
        <Tooltip>
          <TooltipTrigger as-child>
            <Button
              variant="ghost"
              size="icon"
              aria-label="Show me around"
              @click="bookingHelp.startTour()"
            >
              <Icon name="lucide:route" />
            </Button>
          </TooltipTrigger>
          <TooltipContent>Show me around</TooltipContent>
        </Tooltip>
        <Tooltip>
          <TooltipTrigger as-child>
            <Button
              variant="ghost"
              size="icon"
              aria-label="Help"
              @click="helpVisible = true"
            >
              <Icon name="lucide:circle-help" />
            </Button>
          </TooltipTrigger>
          <TooltipContent>Help</TooltipContent>
        </Tooltip>
      </div>
    </template>

    <Dialog v-model:open="helpVisible">
      <DialogContent
        :style="helpMaximized && { maxWidth: 'calc(100% - 4rem)' }"
        :class="helpMaximized && 'h-dvh'"
      >
        <DialogHeader class="pe-16">
          <DialogTitle>Help</DialogTitle>
          <DialogDescription class="sr-only">
            How to find, make and change bookings.
          </DialogDescription>
        </DialogHeader>
        <Button
          variant="ghost"
          size="icon-sm"
          :aria-label="helpMaximized ? 'Restore' : 'Maximise'"
          class="absolute top-2.5 right-11 max-sm:hidden"
          @click="helpMaximized = !helpMaximized"
        >
          <Icon :name="helpMaximized ? 'lucide:minimize-2' : 'lucide:maximize-2'" />
        </Button>

        <article class="prose">
          <ContentRenderer
            v-if="help"
            :value="help"
          />
        </article>
      </DialogContent>
    </Dialog>

    <BookingBuilder
      v-model:open="builderOpen"
      @add="onBuilderAdd"
    />

    <div class="flex flex-wrap items-center gap-3">
      <Label
        for="facility-type"
        class="max-sm:sr-only"
      >Facility type</Label>
      <Select v-model="facilityType">
        <SelectTrigger
          id="facility-type"
          class="min-w-0 flex-1 font-semibold sm:w-60 sm:flex-none"
        >
          <SelectValue placeholder="Select a facility type" />
          <Spinner v-if="facilitiesIsPending" />
        </SelectTrigger>
        <SelectContent>
          <SelectItem
            v-for="type in facilityTypes"
            :key="type"
            :value="type"
          >
            {{ type }}
          </SelectItem>
        </SelectContent>
      </Select>

      <p
        id="calendar-help"
        class="hidden min-w-0 flex-1 basis-0 text-sm text-balance text-muted-foreground lg:block"
      >
        Click and drag to select a slot, or choose times from a list with Book multiple. Double-click a booking to view it.
      </p>

      <Button
        id="book-multiple"
        variant="outline"
        class="me-1 sm:ms-auto"
        @click="builderOpen = true"
      >
        <Icon name="lucide:calendar-range" />
        Book multiple
      </Button>
    </div>

    <div
      id="booking-calendar"
      ref="calendar"
      role="group"
      aria-label="Calendar"
      aria-describedby="calendar-help"
      class="relative flex min-h-80 flex-1"
    >
      <div class="absolute inset-0">
        <VueCal
          v-bind="calOptions"
          @event-dblclick="eventDoubleClick"
          @ready="markView"
          @view-change="onViewChange"
        >
          <template #previous-button>
            <Icon
              name="lucide:chevron-left"
              class="size-5"
            />
            <span class="sr-only">Earlier dates</span>
          </template>

          <template #next-button>
            <Icon
              name="lucide:chevron-right"
              class="size-5"
            />
            <span class="sr-only">Later dates</span>
          </template>

          <template #schedule-heading="{ schedule }">
            <span
              class="line-clamp-2 w-full px-1.5 text-center leading-tight text-balance whitespace-normal"
              :title="schedule.label"
            >{{ schedule.label }}</span>
          </template>

          <template #title="{ id, start, end }">
            {{ id === 'week' ? `${dayFormat.format(start)} – ${df.format(end)}` : weekdayFormat.format(start) }}
          </template>

          <!-- What somebody else has booked is known by what it is for, and what is being picked by when it is -->
          <template #event="{ event }">
            <template v-if="event.notes">
              <p class="vuecal__event-title">
                {{ event.title }}
              </p>
              <p class="vuecal__event-time">
                {{ timesOf(event) }}
              </p>
              <p
                v-for="note in notesThatFit(event)"
                :key="note"
              >
                {{ note }}
              </p>
            </template>
            <template v-else>
              <p
                class="vuecal__event-title tabular-nums"
                :class="{ truncate: isShort(event) }"
              >
                {{ timesOf(event) }}
              </p>
              <p v-if="!isShort(event)">
                {{ event.title }}
              </p>
            </template>
          </template>
        </VueCal>
      </div>

      <BookingHelpGhost
        v-if="bookingHelp.tourStep.value === 'pick' && !selection"
        :touch="bookingHelp.touch.value"
      />

      <Transition
        enter-active-class="transition duration-200 ease-out"
        enter-from-class="translate-y-2 opacity-0"
        leave-active-class="transition duration-150 ease-in"
        leave-to-class="translate-y-2 opacity-0"
      >
        <div
          v-if="bookingHelp.hint.value"
          class="pointer-events-none absolute inset-x-3 bottom-4 z-20 flex justify-center sm:justify-end"
        >
          <BookingHelpHint
            :hint="bookingHelp.hint.value"
            :touch="bookingHelp.touch.value"
            @tour="bookingHelp.showMe"
            @list="pickFromList"
            @close="bookingHelp.dismiss"
          />
        </div>
      </Transition>
    </div>

    <section
      v-if="basket.slots.value.length"
      aria-label="Your list"
      class="border-2 border-dashed border-ink bg-card"
    >
      <div class="flex flex-wrap items-center gap-2 border-b-2 border-dashed border-ink py-1 ps-3 pe-1">
        <h2 class="type-title whitespace-nowrap">
          Your list
        </h2>
        <Badge variant="secondary">
          {{ basket.slots.value.length }}
        </Badge>
        <Button
          v-if="basketClashCount"
          variant="ghost"
          size="sm"
          class="text-destructive max-sm:order-last sm:ms-auto"
          @click="removeClashing"
        >
          Remove {{ basketClashCount }} unavailable
        </Button>
        <Button
          variant="ghost"
          size="sm"
          :class="basketClashCount ? 'max-sm:ms-auto' : 'ms-auto'"
          @click="basket.clear()"
        >
          Clear
        </Button>
      </div>
      <BookingSlotList
        :slots="basket.slots.value"
        :clashes="basketClashes"
        removable
        class="max-h-40 overflow-y-auto"
        @remove="removeFromList"
      />
    </section>

    <!-- What is picked, and on from it, along the bottom of the page however long the page is -->
    <div
      id="booking-summary"
      class="sticky [@media(height<30rem)]:static -bottom-4 z-10 -mx-4 -mb-4 flex flex-col gap-3 border-t-2 border-ink bg-card px-4 pt-3 pb-4 sm:-bottom-6 sm:-mx-6 sm:-mb-6 sm:flex-row sm:items-center sm:justify-between sm:px-6"
    >
      <div class="min-w-0 text-sm">
        <template v-if="selectionSummary">
          <p class="type-title truncate text-lg">
            {{ selectionSummary.facilityName }}
          </p>
          <p class="flex flex-wrap gap-x-3 tabular-nums">
            <span>{{ selectionSummary.date }}</span>
            <span class="font-bold">{{ selectionSummary.time }}</span>
          </p>
          <p
            v-if="selectionSummary.clash"
            class="flex items-center gap-1.5 font-semibold text-destructive"
          >
            <Icon
              name="lucide:circle-alert"
              class="size-4 shrink-0"
            />
            {{ selectionSummary.clash }}
          </p>
        </template>
        <p
          v-else
          class="text-muted-foreground"
        >
          {{ basket.slots.value.length ? 'Select another slot, or continue with your list.' : 'No time slot selected yet.' }}
        </p>
      </div>

      <div class="flex shrink-0 flex-wrap items-center gap-3 pe-1.5 sm:flex-nowrap sm:justify-end">
        <template v-if="selection">
          <Button
            variant="outline"
            class="max-sm:flex-1"
            :disabled="selectionIsWholeDay"
            @click="selectWholeDay"
          >
            <Icon name="lucide:unfold-vertical" />
            All day
          </Button>
          <Button
            variant="outline"
            class="max-sm:flex-1"
            @click="addSelectionToList"
          >
            <Icon name="lucide:list-plus" />
            Add to list
          </Button>
        </template>
        <Button
          id="confirm-selection"
          size="lg"
          class="max-sm:w-full sm:min-w-56"
          :disabled="!slotCount"
          @click="confirmSelection()"
        >
          {{ continueLabel }}
        </Button>
      </div>
    </div>
  </AppPage>
</template>
