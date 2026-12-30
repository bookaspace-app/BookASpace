<script setup lang="ts">
import { toast } from 'vue-sonner'
import { useGetAuthMe, useGetBooking, type Booking } from '~/api'
import type { BookingSlot } from '~/composables/booking-slots'
import type { FormError } from '~/lib/form'

definePageMeta({
  layout: 'app',
})

const { $driver } = useNuxtApp()
const onboarded = useLocalStorage<boolean>('new-confirm-onboarded', false)

const router = useRouter()
const { df, tf } = useFormatter()
const basket = useBookingBasket()
const { data: me } = useGetAuthMe()
const { data: bookings } = useGetBooking()
const { mutate: createMutate, isPending: createIsPending } = useCreateBookingBatchMutation()
const { remember: rememberCustomContact } = useCustomContacts()

const route = useRoute()

onMounted(() => {
  if (!onboarded.value) {
    $driver.setConfig({
      showProgress: true,
      stageRadius: 0,
      overlayColor: '#0a1530',
      overlayOpacity: 0.65,
      nextBtnText: 'Next',
      prevBtnText: 'Previous',
      doneBtnText: 'Done',
      steps: [
        { element: '#contact-name', popover: { title: 'Autocomplete', description: 'Select a contact from the list, or enter one manually.' } },
        {
          element: '#crumbs', popover: {
            title: 'Navigation', description: 'Return to the previous page.', onNextClick() {
              onboarded.value = true
              $driver.moveNext()
            },
          },
        },
      ],
      onCloseClick() {
        onboarded.value = true
      },
    })
    $driver.drive()
  }
})

// A single slot arrives in the URL; several come from the booking list
const querySlot = computed<BookingSlot | undefined>(() => {
  const query = route.query
  if (!query['start-date'] || !query['end-date'] || !query['facility-name']) return undefined

  return {
    id: 'query',
    facilityName: query['facility-name'] as string,
    start: new Date(query['start-date'] as string),
    end: new Date(query['end-date'] as string),
  }
})
const fromList = computed(() => !querySlot.value)
const slots = computed(() => querySlot.value ? [querySlot.value] : basket.slots.value)
const single = computed(() => {
  const [slot] = slots.value
  return slot && slots.value.length === 1 ? { ...slot, ...describeSlot(slot, df, tf) } : undefined
})
const originalQuery = computed(() => (route.query['original-query'] as string | undefined) ?? '')

const clashes = computed(() => findClashes(slots.value, bookings.value))
const serverErrors = ref<Record<number, string>>({})
const problemCount = computed(() => slots.value.filter((_, i) => clashes.value[i] || serverErrors.value[i]).length)
const created = ref<Booking[]>([])
const createdRows = computed(() => created.value.map(({ id, facilityName, startDateTime: start, endDateTime: end }) => {
  const when = start && end ? describeSlot({ start, end }, df, tf) : undefined
  return { id, facilityName, when: when && `${when.date}, ${when.time}` }
}))
let errorToastId: string | number | undefined

watch(slots, () => {
  serverErrors.value = {}
})

function dismissError() {
  if (errorToastId !== undefined) {
    toast.dismiss(errorToastId)
    errorToastId = undefined
  }
}

// On a phone it would cover the buttons of the page that another time is chosen on
onBeforeUnmount(dismissError)

const state = reactive({
  title: '',
  contactName: '',
  contactPhone: '',
  description: '',
})

// Default the contact to the signed-in user, without overwriting anything already entered.
// User phones are stored with the 65 country code; the input only takes the local number.
whenever(me, (user) => {
  if (!state.contactName && user.name) {
    state.contactName = user.name
  }
  if (!state.contactPhone && user.phone && /^65\d{8}$/.test(user.phone)) {
    state.contactPhone = user.phone.slice(2)
  }
}, { immediate: true, once: true })

// What it is for is all there is left to say, as the contact is filled in
const titleInput = useTemplateRef('titleInput')
onMounted(() => titleInput.value?.$el.focus())

function optionSelect({ phone }: { phone: string }) {
  state.contactPhone = phone.slice(2)
}

function removeSlot(index: number) {
  const slot = slots.value[index]
  if (slot && fromList.value) basket.remove([slot.id])
}

function removeProblemSlots() {
  basket.remove(slots.value.filter((_, i) => clashes.value[i] || serverErrors.value[i]).map(s => s.id))
}

function validate(values: typeof state): FormError[] {
  const errors: FormError[] = []

  if (!values.title) {
    errors.push({ name: 'title', message: 'Title is required.' })
  }

  if (!values.contactName) {
    errors.push({ name: 'contactName', message: 'Point of contact is required.' })
  }

  if (!values.contactPhone) {
    errors.push({ name: 'contactPhone', message: 'Phone number is required.' })
  }
  else if (values.contactPhone.length !== 8) {
    errors.push({ name: 'contactPhone', message: 'Enter an 8-digit phone number.' })
  }

  return errors
}

function submit() {
  const submitted = slots.value
  if (!submitted.length || problemCount.value) return

  dismissError()
  createMutate({
    body: {
      title: state.title,
      contactName: state.contactName,
      contactPhone: '65' + state.contactPhone,
      description: state.description,
      slots: submitted.map(slot => ({
        facilityName: slot.facilityName,
        startDateTime: slot.start,
        endDateTime: slot.end,
      })),
    },
  }, {
    onError(error) {
      const e = getProblemDetails(error)
      const slotErrors: Record<number, string> = {}
      const otherErrors: string[] = []
      for (const err of e?.errors ?? []) {
        const match = /^slots\[(\d+)\]/i.exec(err.name ?? '')
        if (match) {
          slotErrors[Number(match[1])] ??= err.reason ?? 'This slot is unavailable'
        }
        else if (err.reason) {
          otherErrors.push(err.reason)
        }
      }
      serverErrors.value = slotErrors

      // The batch is all or nothing, so nothing was booked
      const count = Object.keys(slotErrors).length
      errorToastId = toast.error(submitted.length > 1 && count ? 'Couldn\'t finish bookings' : 'Couldn\'t create booking', {
        description: submitted.length > 1 && count
          ? `${count} ${count === 1 ? 'slot is' : 'slots are'} unavailable. Remove ${count === 1 ? 'it' : 'them'} and try again.`
          : Object.values(slotErrors)[0] ?? otherErrors[0],
      })
    },
    async onSuccess(result) {
      rememberCustomContact({ name: state.contactName, phone: '65' + state.contactPhone })

      if (fromList.value) {
        basket.remove(submitted.map(s => s.id))
      }

      const first = result?.[0]
      if (result?.length === 1 && first?.id) {
        toast.success('Booking created', { description: `${first.facilityName} is booked.` })
        await router.push(`/booking/${first.id}`)
        return
      }

      created.value = result ?? []
      toast.success(`${created.value.length} bookings created`)
    },
  })
}
</script>

<template>
  <AppPage>
    <template #title>
      <AppBreadcrumb
        id="crumbs"
        :items="[
          { label: 'Bookings', to: '/booking' },
          { label: 'New', to: `/booking/new${originalQuery}` },
          { label: querySlot?.facilityName ?? (created.length ? 'Done' : slots.length ? `${slots.length} ${slots.length === 1 ? 'slot' : 'slots'}` : 'Confirm') },
        ]"
      />
    </template>

    <div class="w-full max-w-3xl">
      <section
        v-if="created.length"
        class="space-y-6"
      >
        <div class="flex items-start gap-4">
          <span class="flex size-12 shrink-0 items-center justify-center border-2 border-ink bg-success text-success-foreground">
            <Icon
              name="lucide:check"
              class="size-7"
            />
          </span>
          <div>
            <h2 class="type-display text-3xl sm:text-4xl">
              {{ created.length }} bookings created
            </h2>
            <p class="mt-2 text-muted-foreground">
              A Telegram notification has been sent for each booking.
            </p>
          </div>
        </div>

        <ul class="divide-y divide-border border-2 border-ink bg-card">
          <li
            v-for="booking in createdRows"
            :key="booking.id"
          >
            <NuxtLink
              :to="`/booking/${booking.id}`"
              class="flex items-center justify-between gap-3 px-4 py-3 -outline-offset-2 hover:bg-accent sm:px-5"
            >
              <span class="min-w-0">
                <span class="block truncate font-semibold">{{ booking.facilityName }}</span>
                <span
                  v-if="booking.when"
                  class="block truncate text-sm tabular-nums"
                >{{ booking.when }}</span>
              </span>
              <Icon
                name="lucide:chevron-right"
                class="size-4 shrink-0"
              />
            </NuxtLink>
          </li>
        </ul>

        <div class="flex flex-wrap gap-4 pe-1.5 pb-1.5">
          <Button as-child>
            <NuxtLink :to="`/booking/new${originalQuery}`">
              <Icon name="lucide:calendar-plus" />
              Make another booking
            </NuxtLink>
          </Button>
          <Button
            as-child
            variant="outline"
          >
            <NuxtLink to="/booking">View all bookings</NuxtLink>
          </Button>
        </div>
      </section>

      <Empty v-else-if="!slots.length">
        <EmptyHeader>
          <EmptyMedia variant="icon">
            <Icon name="lucide:calendar-x" />
          </EmptyMedia>
          <EmptyTitle>No time slot selected</EmptyTitle>
          <EmptyDescription>Please select a facility and time from the timeline.</EmptyDescription>
        </EmptyHeader>
        <EmptyContent>
          <Button as-child>
            <NuxtLink :to="`/booking/new${originalQuery}`">Back to new booking</NuxtLink>
          </Button>
        </EmptyContent>
      </Empty>

      <AppForm
        v-else
        :state="state"
        :validate="validate"
        class="space-y-5"
        @submit="submit"
      >
        <div class="flex min-h-8 items-center justify-between gap-3">
          <h2 class="type-title text-xl">
            {{ slots.length === 1 ? 'Confirm your booking' : `Confirm ${slots.length} bookings` }}
          </h2>
          <Button
            v-if="fromList"
            as-child
            variant="secondary"
            size="sm"
          >
            <NuxtLink :to="`/booking/new${originalQuery}`">
              <Icon name="lucide:plus" />
              Add more
            </NuxtLink>
          </Button>
        </div>

        <!-- Marked out but not booked yet, as it is on the calendar: a dashed outline, with a strip of orange pencil -->
        <div class="flex border-2 border-dashed border-ink bg-card">
          <div
            class="hatched w-3 shrink-0 border-e-2 border-dashed border-ink [--border:var(--primary)] sm:w-5"
            aria-hidden="true"
          />
          <div
            v-if="single"
            class="min-w-0 p-4 sm:p-5"
          >
            <p class="type-display text-3xl break-words sm:text-4xl">
              {{ single.facilityName }}
            </p>
            <p class="type-title mt-3 flex flex-wrap gap-x-5 text-xl tabular-nums sm:text-2xl">
              <span>{{ single.date }}</span>
              <span>{{ single.time }}</span>
            </p>
          </div>
          <BookingSlotList
            v-else
            :slots="slots"
            :clashes="clashes"
            :errors="serverErrors"
            :removable="fromList"
            class="max-h-80 min-w-0 flex-1 overflow-y-auto"
            @remove="removeSlot"
          />
        </div>

        <Alert
          v-if="problemCount"
          variant="destructive"
        >
          <Icon name="lucide:circle-alert" />
          <AlertTitle>
            {{ slots.length === 1 ? 'This slot is no longer available.' : `${problemCount} ${problemCount === 1 ? 'slot is' : 'slots are'} unavailable.` }}
          </AlertTitle>
          <AlertDescription>
            <p>
              {{ slots.length === 1 ? 'Head back to the timeline and pick another time.' : 'These slots are booked together. Remove the conflicting ones to continue.' }}
            </p>
            <Button
              v-if="fromList"
              variant="secondary"
              size="sm"
              class="mt-1"
              @click="removeProblemSlots"
            >
              {{ problemCount === 1 ? 'Remove slot' : 'Remove conflicting slots' }}
            </Button>
            <Button
              v-else
              as-child
              variant="secondary"
              size="sm"
              class="mt-1"
            >
              <NuxtLink :to="`/booking/new${originalQuery}`">Choose another time</NuxtLink>
            </Button>
          </AlertDescription>
        </Alert>

        <div class="grid gap-6 py-2 sm:grid-cols-2">
          <AppField
            v-slot="{ control }"
            label="Title"
            name="title"
            required
            class="sm:col-span-2"
          >
            <Input
              v-bind="control"
              ref="titleInput"
              v-model="state.title"
              placeholder="Title"
              class="h-12 text-lg md:text-lg"
            />
          </AppField>

          <AppField
            id="contact-name"
            v-slot="{ control }"
            label="Contact name"
            name="contactName"
            required
          >
            <ContactNameInput
              v-bind="control"
              v-model="state.contactName"
              placeholder="Search contacts"
              @select="optionSelect"
            />
          </AppField>

          <AppField
            v-slot="{ control }"
            label="Contact phone"
            name="contactPhone"
            required
          >
            <PhoneInput
              v-bind="control"
              v-model="state.contactPhone"
              placeholder="8888 9999"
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
        </div>

        <Alert>
          <Icon name="lucide:heart-handshake" />
          <AlertTitle>A quick reminder</AlertTitle>
          <AlertDescription>Book only the time you need, and leave the space clean for the next group.</AlertDescription>
        </Alert>

        <Button
          type="submit"
          size="lg"
          class="me-1.5 mb-1.5 max-sm:w-[calc(100%-0.375rem)] sm:px-10"
          :loading="createIsPending"
          :disabled="!!problemCount"
        >
          {{ slots.length === 1 ? 'Confirm' : `Confirm ${slots.length} bookings` }}
        </Button>
      </AppForm>
    </div>
  </AppPage>
</template>
