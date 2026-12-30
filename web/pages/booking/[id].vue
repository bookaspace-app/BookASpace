<script setup lang="ts">
import { CalendarDate, getLocalTimeZone, today, type DateValue } from '@internationalized/date'
import { toast } from 'vue-sonner'
import { useGetAuthMe, useGetBooking, useGetBookingById } from '~/api'
import type { FormError } from '~/lib/form'

definePageMeta({
  layout: 'app',
})

const id = useRoute().params.id as string

const { data: me, isPending: meIsPending } = useGetAuthMe()
const { df, tf } = useFormatter()
const { data: booking, isPending: bookingIsPending, error: bookingError } = useGetBookingById({ path: { id } })
const { data: bookings } = useGetBooking()
const { remember: rememberCustomContact } = useCustomContacts()

const { mutate: deleteMutate, isPending: deleteIsPending } = useDeleteBookingMutation()
const { mutate: updateMutate, isPending: updateIsPending } = useUpdateBookingMutation()

const state = reactive({ title: '', contactName: '', contactPhone: '', description: '' })
const deleteConfirmationDialog = ref(false)

const isOwnBooking = computed(() => !!booking.value && !!me.value && booking.value.user?.phone === me.value.phone)

// Anyone in the booker's team can cancel the booking, and admins can cancel any booking
const canCancel = computed(() => {
  if (!booking.value || !me.value) return false
  if (isOwnBooking.value || me.value.isAdmin) return true
  return !!me.value.teamName && me.value.teamName === booking.value.user?.teamName
})

// Time slot
const times = Array.from({ length: 48 }, (_, i) => {
  const hours = Math.floor(i / 2)
  const minutes = i % 2 ? 30 : 0
  return {
    value: `${String(hours).padStart(2, '0')}:${String(minutes).padStart(2, '0')}`,
    label: tf.format(new Date(2000, 0, 1, hours, minutes)),
  }
})

// shallowRef keeps the DateValue class types intact for Calendar
const startDay = shallowRef<DateValue>()
const endDay = shallowRef<DateValue>()
const startTime = ref('00:00')
const endTime = ref('00:00')

function toCalendarDate(date: Date) {
  return new CalendarDate(date.getFullYear(), date.getMonth() + 1, date.getDate())
}

function toTime(date: Date) {
  return `${String(date.getHours()).padStart(2, '0')}:${String(date.getMinutes()).padStart(2, '0')}`
}

function toDateTime(day: DateValue | undefined, time: string) {
  if (!day) return undefined
  const [hours, minutes] = time.split(':').map(Number)
  const date = day.toDate(getLocalTimeZone())
  date.setHours(hours ?? 0, minutes ?? 0, 0, 0)
  return date
}

function resetTimeSlot() {
  const start = booking.value?.startDateTime
  const end = booking.value?.endDateTime
  if (!start || !end) return
  startDay.value = toCalendarDate(start)
  startTime.value = toTime(start)
  endDay.value = toCalendarDate(end)
  endTime.value = toTime(end)
}

const newStart = computed(() => toDateTime(startDay.value, startTime.value))
const newEnd = computed(() => toDateTime(endDay.value, endTime.value))

const timeChanged = computed(() => {
  const start = booking.value?.startDateTime
  const end = booking.value?.endDateTime
  if (!start || !end || !newStart.value || !newEnd.value) return false
  return newStart.value.getTime() !== start.getTime() || newEnd.value.getTime() !== end.getTime()
})

// Re-evaluated every minute so a booking that starts or ends while the page is open locks accordingly
const now = useNow({ interval: 60_000 })
const hasStarted = computed(() => !!booking.value?.startDateTime && booking.value.startDateTime <= now.value)
const isOver = computed(() => !!booking.value?.endDateTime && booking.value.endDateTime <= now.value)
const minDate = today(getLocalTimeZone())

const rescheduleProblem = computed(() => {
  const start = booking.value?.startDateTime
  const end = booking.value?.endDateTime
  if (!timeChanged.value || !start || !end || !newStart.value || !newEnd.value) return undefined
  return findRescheduleProblem(
    { id: booking.value?.id, facilityName: booking.value?.facilityName, start, end },
    { start: newStart.value, end: newEnd.value },
    bookings.value,
    now.value,
  )
})

const rescheduleError = computed(() => {
  const problem = rescheduleProblem.value
  switch (problem?.kind) {
    case 'over': return 'This booking has ended and its time can no longer be changed.'
    case 'started': return 'This booking has started, so only its end time can be changed.'
    case 'past': return 'The new time slot must be in the future.'
    case 'order': return 'End time must be after the start time.'
    case 'interval': return 'Times must be on the hour or half hour.'
    case 'existing': {
      const other = problem.booking
      const by = other.user?.teamName ? ` (${other.user.teamName})` : ''
      return `Conflicts with "${other.title}"${by}, ${describeRange(other.startDateTime, other.endDateTime)}.`
    }
    default: return undefined
  }
})

function describeRange(start?: Date | null, end?: Date | null) {
  if (!start || !end) return ''
  const sameDay = toCalendarDate(start).compare(toCalendarDate(end)) === 0
  return sameDay
    ? `${df.format(start)}, ${tf.format(start)} – ${tf.format(end)}`
    : `${df.format(start)}, ${tf.format(start)} – ${df.format(end)}, ${tf.format(end)}`
}

const when = computed(() => {
  const { startDateTime: start, endDateTime: end } = booking.value ?? {}
  return start && end ? describeSlot({ start, end }, df, tf) : undefined
})

const timeSlotHelp = computed(() => {
  if (isOver.value) return 'This booking has ended and its time can no longer be changed.'
  if (hasStarted.value) return 'This booking has started, so only its end time can be changed.'
  return undefined
})

// What there is to know about it that isn't in its heading. Who can change it sees the rest in the form.
const details = computed(() => {
  const { user, contactName, contactPhone, description } = booking.value ?? {}
  return [
    { label: 'Booked by', value: [user?.name, user?.teamName && `(${user.teamName})`].filter(Boolean).join(' ') || 'Somebody who has left', phone: user?.phone },
    { label: 'Contact', value: contactName || 'Nobody', phone: contactPhone },
    ...(description && !isOwnBooking.value ? [{ label: 'Description', value: description, phone: undefined }] : []),
  ]
})

const whatsAppLink = (phone?: string | null) => (phone ? `https://api.whatsapp.com/send?phone=${phone}` : undefined)

// Contact phones are stored with the 65 country code; the input only takes the local number. Any other kind of number is left as it is.
function toLocalPhone(phone?: string | null) {
  return phone && /^65\d{8}$/.test(phone) ? phone.slice(2) : phone ?? ''
}

const toStoredPhone = (phone: string) => /^\d{8}$/.test(phone) ? `65${phone}` : phone

whenever(booking, (newBooking) => {
  Object.assign(state, {
    title: newBooking.title ?? '',
    contactName: newBooking.contactName ?? '',
    contactPhone: toLocalPhone(newBooking.contactPhone),
    description: newBooking.description ?? '',
  })
  resetTimeSlot()
}, { immediate: true })

function optionSelect({ phone }: { phone: string }) {
  state.contactPhone = toLocalPhone(phone)
}

function validate(values: typeof state): FormError[] {
  const errors: FormError[] = []

  if (!values.title.trim()) {
    errors.push({ name: 'title', message: 'Title is required.' })
  }

  // A number from before there was a check is only looked at once it is changed
  if (values.contactPhone && values.contactPhone !== toLocalPhone(booking.value?.contactPhone) && !/^\d{8}$/.test(values.contactPhone)) {
    errors.push({ name: 'contactPhone', message: 'Enter an 8-digit phone number.' })
  }

  return errors
}

function showError(summary: string, error: unknown) {
  toast.error(summary, { description: getErrorReasons(error)[0] ?? getProblemDetails(error)?.title })
}

function deleteBooking() {
  deleteMutate({ path: { id } }, {
    async onSuccess() {
      deleteConfirmationDialog.value = false
      toast.success('Booking cancelled.', { duration: 3000 })
      await navigateTo('/booking')
    },
    onError(error) {
      showError('Failed to cancel the booking.', error)
    },
  })
}

function updateBooking() {
  const contactPhone = toStoredPhone(state.contactPhone)
  updateMutate({
    path: { id },
    body: {
      title: state.title,
      description: state.description,
      contactName: state.contactName,
      contactPhone,
      // Leaving the times out keeps the current time slot
      startDateTime: timeChanged.value ? newStart.value : undefined,
      endDateTime: timeChanged.value ? newEnd.value : undefined,
    },
  }, {
    async onSuccess() {
      rememberCustomContact({ name: state.contactName, phone: contactPhone })
      toast.success('Booking updated.', { duration: 3000 })
    },
    onError(error) {
      showError('Failed to update the booking.', error)
    },
  })
}
</script>

<template>
  <AppPage>
    <template #title>
      <AppBreadcrumb
        :items="[
          { label: 'Bookings', to: '/booking' },
          { label: booking?.facilityName ?? (bookingError ? 'Not found' : 'Loading...') },
        ]"
      />
    </template>

    <template
      v-if="booking"
      #actions
    >
      <Button
        variant="secondary"
        aria-label="Cancel booking"
        :disabled="!canCancel"
        @click="deleteConfirmationDialog = true"
      >
        <Icon name="lucide:calendar-x" />
        <span class="max-sm:hidden">Cancel booking</span>
      </Button>
    </template>

    <Dialog v-model:open="deleteConfirmationDialog">
      <DialogContent>
        <DialogHeader>
          <DialogTitle>Cancel booking</DialogTitle>
          <DialogDescription>Are you sure you want to cancel this booking?</DialogDescription>
        </DialogHeader>

        <Alert variant="destructive">
          <Icon name="lucide:triangle-alert" />
          <AlertDescription>Cancellation is permanent and cannot be undone.</AlertDescription>
        </Alert>

        <p
          v-if="!isOwnBooking && booking?.user?.name"
          class="text-sm"
        >
          This booking was made by <strong>{{ booking.user.name }}</strong>.
          They will be notified on Telegram that you cancelled it.
        </p>

        <DialogFooter>
          <Button
            variant="destructive"
            :loading="deleteIsPending"
            @click="deleteBooking"
          >
            <Icon name="lucide:calendar-x" />
            Cancel booking
          </Button>
          <Button
            variant="ghost"
            @click="deleteConfirmationDialog = false"
          >
            Keep booking
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>

    <div class="flex w-full max-w-3xl flex-col gap-8">
      <div
        v-if="bookingIsPending || meIsPending"
        class="space-y-8"
      >
        <Skeleton class="h-40 w-full" />
        <Skeleton class="h-80 w-full" />
      </div>

      <Empty v-else-if="!booking">
        <EmptyHeader>
          <EmptyMedia variant="icon">
            <Icon name="lucide:calendar-x" />
          </EmptyMedia>
          <EmptyTitle>Booking not found</EmptyTitle>
          <EmptyDescription>This booking may have been cancelled.</EmptyDescription>
        </EmptyHeader>
        <EmptyContent>
          <Button
            as-child
            variant="outline"
          >
            <NuxtLink to="/booking">All bookings</NuxtLink>
          </Button>
        </EmptyContent>
      </Empty>

      <template v-else>
        <!-- The block it is on the timeline, close up: orange while it is underway -->
        <div
          class="solid me-3 flex flex-col gap-5 p-5 [--rest:10px] sm:p-6"
          :class="hasStarted && !isOver ? 'solid-primary bg-primary text-primary-foreground' : 'bg-secondary'"
        >
          <div class="flex flex-wrap items-start justify-between gap-3">
            <h2 class="type-display min-w-0 text-3xl break-words sm:text-4xl">
              {{ booking.facilityName }}
            </h2>
            <Badge
              v-if="hasStarted"
              variant="outline"
            >
              {{ isOver ? 'Over' : 'Underway' }}
            </Badge>
          </div>

          <div>
            <p
              v-if="when"
              class="type-title flex flex-wrap gap-x-5 text-xl tabular-nums sm:text-2xl"
            >
              <span>{{ when.date }}</span>
              <span>{{ when.time }}</span>
            </p>
            <p class="mt-1 break-words">
              {{ booking.title || 'Untitled booking' }}
            </p>
          </div>
        </div>

        <dl class="divide-y divide-border border-2 border-ink bg-card">
          <div
            v-for="detail in details"
            :key="detail.label"
            class="grid gap-1 px-4 py-3 sm:grid-cols-[10rem_1fr] sm:gap-4 sm:px-5"
          >
            <dt class="text-sm text-muted-foreground">
              {{ detail.label }}
            </dt>
            <dd class="flex min-w-0 flex-wrap items-center justify-between gap-x-4 gap-y-1">
              <span class="min-w-0 font-semibold break-words whitespace-pre-line">{{ detail.value }}</span>
              <a
                v-if="detail.phone"
                :href="whatsAppLink(detail.phone)"
                target="_blank"
                :aria-label="`Message ${detail.value} on WhatsApp`"
                class="inline-flex items-center gap-1.5 text-sm tabular-nums underline decoration-primary decoration-2 underline-offset-4 hover:decoration-4"
              >
                <Icon name="simple-icons:whatsapp" />
                {{ detail.phone }}
              </a>
            </dd>
          </div>
        </dl>

        <p
          v-if="!isOwnBooking"
          class="text-sm text-muted-foreground"
        >
          Only the person who made this booking can save changes.
        </p>

        <AppForm
          v-else
          :state="state"
          :validate="validate"
          @submit="updateBooking"
        >
          <Card>
            <CardHeader>
              <CardTitle>
                Change this booking
              </CardTitle>
            </CardHeader>

            <CardContent class="grid gap-5 sm:grid-cols-2">
              <AppField
                v-slot="{ control }"
                label="Title"
                name="title"
                required
                class="sm:col-span-2"
              >
                <Input
                  v-bind="control"
                  v-model="state.title"
                />
              </AppField>

              <AppField
                v-slot="{ control }"
                label="Contact name"
                name="contactName"
              >
                <ContactNameInput
                  v-bind="control"
                  v-model="state.contactName"
                  @select="optionSelect"
                />
              </AppField>

              <AppField
                v-slot="{ control }"
                label="Contact phone"
                name="contactPhone"
              >
                <PhoneInput
                  v-bind="control"
                  v-model="state.contactPhone"
                />
              </AppField>

              <AppField
                v-slot="{ control }"
                label="Description"
                name="description"
                class="sm:col-span-2"
              >
                <Textarea
                  v-bind="control"
                  v-model="state.description"
                  rows="3"
                />
              </AppField>

              <AppField
                v-slot="{ control }"
                label="Start"
                name="start"
              >
                <div class="flex gap-2">
                  <Popover v-slot="{ close }">
                    <PopoverTrigger as-child>
                      <Button
                        v-bind="control"
                        variant="secondary"
                        :disabled="hasStarted"
                        :aria-invalid="rescheduleError ? true : undefined"
                        class="flex-1 justify-start font-normal"
                      >
                        <Icon name="lucide:calendar" />
                        {{ startDay ? df.format(startDay.toDate(getLocalTimeZone())) : 'Choose date' }}
                      </Button>
                    </PopoverTrigger>
                    <PopoverContent
                      align="start"
                      class="w-auto p-0"
                    >
                      <Calendar
                        v-model="startDay"
                        :min-value="minDate"
                        initial-focus
                        @update:model-value="close"
                      />
                    </PopoverContent>
                  </Popover>

                  <Select
                    v-model="startTime"
                    :disabled="hasStarted"
                  >
                    <SelectTrigger
                      aria-label="Start time"
                      class="w-32 tabular-nums"
                    >
                      <SelectValue />
                    </SelectTrigger>
                    <SelectContent>
                      <SelectItem
                        v-for="time in times"
                        :key="time.value"
                        :value="time.value"
                      >
                        {{ time.label }}
                      </SelectItem>
                    </SelectContent>
                  </Select>
                </div>
              </AppField>

              <AppField
                v-slot="{ control }"
                label="End"
                :error="rescheduleError"
              >
                <div class="flex gap-2">
                  <Popover v-slot="{ close }">
                    <PopoverTrigger as-child>
                      <Button
                        v-bind="control"
                        variant="secondary"
                        :disabled="isOver"
                        class="flex-1 justify-start font-normal"
                      >
                        <Icon name="lucide:calendar" />
                        {{ endDay ? df.format(endDay.toDate(getLocalTimeZone())) : 'Choose date' }}
                      </Button>
                    </PopoverTrigger>
                    <PopoverContent
                      align="start"
                      class="w-auto p-0"
                    >
                      <Calendar
                        v-model="endDay"
                        :min-value="startDay ?? minDate"
                        initial-focus
                        @update:model-value="close"
                      />
                    </PopoverContent>
                  </Popover>

                  <Select
                    v-model="endTime"
                    :disabled="isOver"
                  >
                    <SelectTrigger
                      aria-label="End time"
                      class="w-32 tabular-nums"
                    >
                      <SelectValue />
                    </SelectTrigger>
                    <SelectContent>
                      <SelectItem
                        v-for="time in times"
                        :key="time.value"
                        :value="time.value"
                      >
                        {{ time.label }}
                      </SelectItem>
                    </SelectContent>
                  </Select>
                </div>
              </AppField>

              <p
                v-if="timeSlotHelp"
                class="text-sm text-muted-foreground sm:col-span-2"
              >
                {{ timeSlotHelp }}
              </p>

              <p
                v-if="timeChanged"
                class="flex flex-wrap items-center gap-x-4 gap-y-1 border-t border-border pt-4 text-sm tabular-nums sm:col-span-2"
              >
                Currently {{ describeRange(booking.startDateTime, booking.endDateTime) }}
                <Button
                  variant="link"
                  @click="resetTimeSlot"
                >
                  Undo time change
                </Button>
              </p>
            </CardContent>

            <CardFooter class="border-t border-border [.border-t]:pt-5">
              <Button
                type="submit"
                :loading="updateIsPending"
                :disabled="!!rescheduleError"
              >
                <Icon name="lucide:save" />
                Save
              </Button>
            </CardFooter>
          </Card>
        </AppForm>
      </template>
    </div>
  </AppPage>
</template>
