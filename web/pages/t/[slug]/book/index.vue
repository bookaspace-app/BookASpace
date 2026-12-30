<script setup lang="ts">
import { VueCal } from 'vue-cal'
import 'vue-cal/style'
import { toast } from 'vue-sonner'
import { useGetOrgBookings, useGetOrgFacilitiesBookable } from '~/api'
import { fromDate } from '@internationalized/date'
import { addDaysIn, describeSlot, findClashes, fromWall, MAX_BATCH_SLOTS, startOfDayIn, toWall, wholeDay, type KnownBooking, type Slot, type SlotClash } from '~/lib/slots'

definePageMeta({
  layout: 'tenant',
})

useHead({ title: 'New booking' })

const router = useRouter()
const colorMode = useColorMode()
const { slug, org, timeZone, path } = useTenant()
const { df, tf } = useTenantFormatter()
const basket = useTenantBasket()
const now = useNow({ interval: 60_000 })

const zone = computed(() => ({ timeZone: timeZone.value, slotMinutes: org.value?.slotMinutes ?? 30 }))
const selection = ref<Slot>()
const builderOpen = ref(false)
const calendar = useTemplateRef<HTMLElement>('calendar')
const calendarReady = ref(false)

const { data: facilities, isPending: facilitiesIsPending } = useGetOrgFacilitiesBookable({ path: computed(() => ({ slug: slug.value })) })

const facilityGroups = computed(() => [...new Set(facilities.value?.map(f => f.category ?? 'Other'))])
const facilityGroup = useRouteQuery<string>('facility-type')
whenever(facilityGroups, (groups) => {
  if (!facilityGroup.value || !groups.includes(facilityGroup.value)) {
    facilityGroup.value = groups[0] ?? ''
  }
}, { immediate: true })
watch(facilityGroup, () => {
  selection.value = undefined
})

const inGroup = computed(() => facilities.value?.filter(f => (f.category ?? 'Other') === facilityGroup.value) ?? [])
const scheduleOf = (facilityId: string) => inGroup.value.findIndex(f => f.id === facilityId) + 1

// The calendar draws the time on the wall in the organization, whichever time zone the browser is in
const startDate = useRouteQuery('start-date')
const view = useRouteQuery<string>('view', 'day')
// Where it opens. From then on it goes from day to day by itself, and says where it is in `onViewChange`.
const openOn = startDate.value ? new Date(String(startDate.value)) : toWall(now.value, timeZone.value)
const viewWindow = ref<{ from: Date, to: Date }>()
const window = computed(() => viewWindow.value ?? { from: startOfDayIn(now.value, timeZone.value), to: addDaysIn(startOfDayIn(now.value, timeZone.value), 7, timeZone.value) })

const { data: bookings } = useGetOrgBookings({
  path: computed(() => ({ slug: slug.value })),
  query: computed(() => ({ from: window.value.from, to: window.value.to, mine: false })),
})

// The slots in the list may be on other days than the ones on show, so what they would clash with is read for their days too
const basketSpan = computed(() => {
  const slots = basket.slots.value
  if (!slots.length) {
    return undefined
  }

  return { from: new Date(Math.min(...slots.map(s => s.start.getTime()))), to: new Date(Math.max(...slots.map(s => s.end.getTime()))) }
})
const basketSpanFits = computed(() => !!basketSpan.value && basketSpan.value.to.getTime() - basketSpan.value.from.getTime() <= 93 * 86_400_000)
const { data: basketBookings } = useGetOrgBookings({
  path: computed(() => ({ slug: slug.value })),
  query: computed(() => ({ from: basketSpan.value?.from, to: basketSpan.value?.to, mine: false })),
}, { query: { enabled: basketSpanFits } })

const known = computed<KnownBooking[]>(() => {
  const byId = new Map<string, KnownBooking>()
  for (const b of [...(bookings.value ?? []), ...(basketBookings.value ?? [])]) {
    byId.set(b.id, { id: b.id, facilityId: b.facilityId, startDateTime: b.startDateTime, endDateTime: b.endDateTime, title: b.title, bookedBy: b.bookedBy })
  }
  return [...byId.values()]
})

const calOptions = computed(() => {
  const events = []

  for (const booking of bookings.value ?? []) {
    const schedule = scheduleOf(booking.facilityId)
    if (!schedule) continue
    events.push({
      id: booking.id,
      start: toWall(booking.startDateTime, timeZone.value),
      end: toWall(booking.endDateTime, timeZone.value),
      schedule,
      class: 'solid',
      title: booking.title,
      notes: [booking.bookedBy.displayName, booking.contactName !== booking.bookedBy.displayName && booking.contactName, booking.contactPhone, booking.description].filter(Boolean),
      draggable: false,
      resizable: false,
      deletable: false,
    })
  }

  // Slots already added to the list
  for (const slot of basket.slots.value) {
    const schedule = scheduleOf(slot.facilityId)
    if (!schedule) continue
    events.push({
      id: `basket-${slot.id}`,
      start: toWall(slot.start, timeZone.value),
      end: toWall(slot.end, timeZone.value),
      schedule,
      title: 'In your list',
      class: 'queued-booking',
      draggable: false,
      resizable: false,
      deletable: false,
    })
  }

  // The slot being picked, kept here rather than inside vue-cal so it survives data refreshes
  if (selection.value && scheduleOf(selection.value.facilityId)) {
    events.push({
      id: 'new-booking',
      start: toWall(selection.value.start, timeZone.value),
      end: toWall(selection.value.end, timeZone.value),
      schedule: scheduleOf(selection.value.facilityId),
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
    snapToInterval: zone.value.slotMinutes,
    eventCreateMinDrag: 20,
    timeStep: zone.value.slotMinutes,
    editableEvents: true,
    minDate: toWall(now.value, timeZone.value),
    dark: colorMode.value === 'dark',
    schedules: inGroup.value.map(f => ({ label: f.name })),
    events,
    onReady,
    onEventCreate,
    onEventResizeEnd,
    onEventDrop,
    style: 'flex: 1',
  }
})

// The dates the calendar has are as the browser reads what is on the wall in the organization, so that is how they are written too
const wallFormat = (options: Intl.DateTimeFormatOptions) => {
  const format = new Intl.DateTimeFormat('en-SG', options)
  return (date: Date) => format.format(date)
}
const wallTime = wallFormat({ timeStyle: 'short' })
const wallDay = wallFormat({ day: 'numeric', month: 'short' })
const wallDate = wallFormat({ day: 'numeric', month: 'short', year: 'numeric' })
const wallWeekday = wallFormat({ weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' })
const wallTimes = (event: { start: Date, end: Date }) => `${wallTime(event.start)} – ${wallTime(event.end)}`

// The calendar works from the browser's clock for what it draws of now, which is only right if the browser is where the organization is
const zoneDiffers = computed(() => fromDate(now.value, timeZone.value).offset !== -now.value.getTimezoneOffset() * 60_000)

const facilityNames = computed(() => facilities.value?.map(f => ({ id: f.id, name: f.name })) ?? [])
const nameOf = (facilityId: string) => facilityNames.value.find(f => f.id === facilityId)?.name ?? ''

const basketClashes = computed(() => findClashes(basket.slots.value, known.value, now.value))
const basketClashCount = computed(() => basketClashes.value.filter(Boolean).length)

const clashMessages: Record<SlotClash['kind'], string> = {
  past: 'This time has already passed',
  existing: 'Conflicts with an existing booking',
  selection: 'Overlaps a slot in your list',
}

const selectionSummary = computed(() => {
  if (!selection.value) return undefined

  const clash = findClashes([...basket.slots.value, selection.value], known.value, now.value).at(-1)
  return {
    facilityName: nameOf(selection.value.facilityId),
    ...describeSlot(selection.value, df.value, tf.value, timeZone.value),
    clash: clash && clashMessages[clash.kind],
  }
})

const selectionIsWholeDay = computed(() => {
  if (!selection.value) return false
  const whole = wholeDay(selection.value.start, now.value, zone.value)
  return whole.start.getTime() === selection.value.start.getTime() && whole.end.getTime() === selection.value.end.getTime()
})

// The walkthrough, the first time and when asked for, and help for whoever looks stuck picking a time
const bookingHelp = useBookingHelp(calendar, {
  selection,
  ready: computed(() => calendarReady.value && !!facilities.value?.length),
  empty: computed(() => !selection.value && !basket.slots.value.length),
})

function showAround() {
  bookingHelp.startTour()
}

function pickFromList() {
  bookingHelp.dismiss()
  openBuilder()
}

const slotCount = computed(() => basket.slots.value.length + (selection.value ? 1 : 0))
const continueLabel = computed(() => basket.slots.value.length
  ? `Continue with ${slotCount.value} ${slotCount.value === 1 ? 'slot' : 'slots'}`
  : 'Confirm selection')

function openBuilder() {
  builderOpen.value = true
}

function onReady() {
  calendarReady.value = true
}

// Opens a little before now, so that the line for now is in view, and at today in a week, which several facilities make wider than the page.
// vue-cal draws the other view once the one before has slid away, so it is given a moment.
watch([view, calendarReady, () => !!facilities.value], () => setTimeout(() => {
  const scrollable = calendar.value?.querySelector('.vuecal__scrollable')
  const day = scrollable?.querySelector<HTMLElement>('.vuecal__cell--today') ?? scrollable?.querySelector<HTMLElement>('.vuecal__cell')
  if (!scrollable || !day) {
    return
  }

  const wall = toWall(now.value, timeZone.value)
  const minutes = Math.max(wall.getHours() * 60 + wall.getMinutes() - 40, 0)
  scrollable.scrollTo({ left: day.offsetLeft, top: day.offsetHeight * minutes / (24 * 60) })
}, 350))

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

  const { start, end } = wholeDay(selection.value.start, now.value, zone.value)
  if (end <= start) {
    toast.warning('Cannot select full day', { description: 'This day has already ended. Please select a future date to book the entire day.', ...notice })
    return
  }

  selection.value = { facilityId: selection.value.facilityId, start, end }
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

function onBuilderAdd(slots: Slot[]) {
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

async function confirmSelection() {
  if (!slotCount.value) {
    return
  }

  if (selection.value) {
    if (!hasRoomFor(1)) return
    basket.add([selection.value])
    selection.value = undefined
  }

  await router.push(path('book', 'confirm'))
}

function facilityOf(event: { schedule: number }) {
  const facility = inGroup.value[event.schedule - 1]
  if (!facility) {
    throw new Error('Invalid facility')
  }
  return facility.id
}

function pick(event: { start: Date | string, end: Date | string, schedule: number }) {
  selection.value = { facilityId: facilityOf(event), start: fromWall(new Date(event.start), timeZone.value), end: fromWall(new Date(event.end), timeZone.value) }
}

async function onEventResizeEnd({ event, ...rest }: { event: { start: Date, end: Date, schedule: number }, overlaps: unknown[] }) {
  if (rest.overlaps.length) {
    return false
  }

  pick(event)
  return true
}

async function onEventDrop({ event, ...rest }: { event: { start: Date, end: Date, schedule: number }, overlaps: unknown[] }) {
  if (rest.overlaps.length) {
    return false
  }

  pick(event)
  return true
}

async function onEventCreate({ event, resolve }: { event: { start: Date, end: Date, schedule: number }, resolve: (keep: boolean) => void }) {
  pick(event)

  // The selection is rendered from `calOptions.events`, so don't let vue-cal keep its own copy
  resolve(false)
}

async function eventDoubleClick({ event }: { event: { id: string | number } }) {
  if (event.id === 'new-booking' || String(event.id).startsWith('basket-')) {
    return
  }

  await router.push(path('bookings', String(event.id)))
}

// Which of vue-cal's Day and Week is on is only a class on it
async function markView() {
  await nextTick()
  for (const button of document.querySelectorAll('#booking-calendar .vuecal__view-button')) {
    button.setAttribute('aria-pressed', String(button.classList.contains('vuecal__view-button--active')))
  }
}

function onViewChange({ start, end, id }: { start: Date, end: Date, id: string }) {
  markView()
  startDate.value = new Date(start).toISOString()
  view.value = id
  selection.value = undefined
  viewWindow.value = { from: fromWall(new Date(start), timeZone.value), to: fromWall(new Date(end), timeZone.value) }
}
</script>

<template>
  <AppPage>
    <template #title>
      <AppBreadcrumb
        :items="[
          { label: 'Bookings', to: path() },
          { label: 'New' },
        ]"
      />
    </template>

    <template #actions>
      <DropdownMenu>
        <DropdownMenuTrigger as-child>
          <Button
            variant="ghost"
            size="icon"
            aria-label="Help"
          >
            <Icon name="lucide:circle-help" />
          </Button>
        </DropdownMenuTrigger>
        <DropdownMenuContent align="end">
          <DropdownMenuItem @select="showAround">
            <Icon name="lucide:route" />
            Show me around
          </DropdownMenuItem>
          <DropdownMenuItem as-child>
            <NuxtLink :to="path('guide')">
              <Icon name="lucide:book-open" />
              How to book
            </NuxtLink>
          </DropdownMenuItem>
        </DropdownMenuContent>
      </DropdownMenu>
    </template>

    <TenantBookingBuilder
      v-model:open="builderOpen"
      @add="onBuilderAdd"
    />

    <Empty v-if="!facilitiesIsPending && !facilities?.length">
      <EmptyHeader>
        <EmptyMedia variant="icon">
          <Icon name="lucide:calendar-x" />
        </EmptyMedia>
        <EmptyTitle>No bookable facilities available</EmptyTitle>
        <EmptyDescription>An administrator needs to add facilities or grant booking access to your team.</EmptyDescription>
      </EmptyHeader>
    </Empty>

    <template v-else>
      <div class="flex flex-wrap items-center gap-3">
        <Label
          for="facility-type"
          class="max-sm:sr-only"
        >Facility type</Label>
        <Select v-model="facilityGroup">
          <SelectTrigger
            id="facility-type"
            class="min-w-0 flex-1 font-semibold sm:w-60 sm:flex-none"
          >
            <SelectValue placeholder="Select a facility type" />
          </SelectTrigger>
          <SelectContent>
            <SelectItem
              v-for="group in facilityGroups"
              :key="group"
              :value="group"
            >
              {{ group }}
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
          @click="openBuilder"
        >
          <Icon name="lucide:calendar-range" />
          Book multiple
        </Button>
      </div>

      <p
        v-if="zoneDiffers"
        class="-mt-2 flex items-center gap-2 text-sm text-muted-foreground"
      >
        <Icon
          name="lucide:globe"
          class="size-4 shrink-0"
        />
        Times are shown in {{ org?.name }}'s time zone ({{ timeZone }}).
      </p>

      <div
        id="booking-calendar"
        ref="calendar"
        role="group"
        aria-label="Calendar"
        aria-describedby="calendar-help"
        class="relative flex min-h-80 flex-1"
        :class="{ 'zone-differs': zoneDiffers }"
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
              {{ id === 'week' ? `${wallDay(start)} – ${wallDate(end)}` : wallWeekday(start) }}
            </template>

            <!-- What somebody else has booked is known by what it is for, and what is being picked by when it is -->
            <template #event="{ event }">
              <template v-if="event.notes">
                <p class="vuecal__event-title">
                  {{ event.title }}
                </p>
                <p class="vuecal__event-time">
                  {{ wallTimes(event) }}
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
                  {{ wallTimes(event) }}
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
        class="border-2 border-ink bg-card"
      >
        <div class="flex flex-wrap items-center gap-2 border-b-2 border-ink py-1 ps-3 pe-1">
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
        <TenantSlotList
          :slots="basket.slots.value"
          :facilities="facilityNames"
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

        <div class="flex flex-wrap items-center gap-3 pe-1.5 sm:shrink-0 sm:flex-nowrap">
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
            class="w-full sm:w-auto sm:min-w-52"
            :disabled="!slotCount"
            @click="confirmSelection"
          >
            {{ continueLabel }}
          </Button>
        </div>
      </div>
    </template>
  </AppPage>
</template>
