<script setup lang="ts">
import type { FormError } from '~/lib/form'
import { toast } from 'vue-sonner'
import { usePostOrgBookings, useGetOrgBookings, useGetOrgFacilitiesBookable, type OrgBookingsBookingResponse } from '~/api'
import { describeSlot, findClashes, type KnownBooking } from '~/lib/slots'

definePageMeta({
  layout: 'tenant',
})

useHead({ title: 'Confirm booking' })

const router = useRouter()
const invalidateBookings = useInvalidateBookings()
const { slug, org, timeZone, path } = useTenant()
const { df, tf } = useTenantFormatter()
const basket = useTenantBasket()
const now = useNow({ interval: 60_000 })

const { data: facilities } = useGetOrgFacilitiesBookable({ path: computed(() => ({ slug: slug.value })) })
const facilityNames = computed(() => facilities.value?.map(f => ({ id: f.id, name: f.name })) ?? [])
const slots = computed(() => basket.slots.value)

// What the slots would clash with is read for their days, when that is a span that can be asked for
const span = computed(() => {
  if (!slots.value.length) {
    return undefined
  }

  return { from: new Date(Math.min(...slots.value.map(s => s.start.getTime()))), to: new Date(Math.max(...slots.value.map(s => s.end.getTime()))) }
})
const spanFits = computed(() => !!span.value && span.value.to.getTime() - span.value.from.getTime() <= 93 * 86_400_000)
const { data: bookings } = useGetOrgBookings({
  path: computed(() => ({ slug: slug.value })),
  query: computed(() => ({ from: span.value?.from, to: span.value?.to, mine: false })),
}, { query: { enabled: spanFits } })

const known = computed<KnownBooking[]>(() => (bookings.value ?? []).map(b => ({ id: b.id, facilityId: b.facilityId, startDateTime: b.startDateTime, endDateTime: b.endDateTime, title: b.title, bookedBy: b.bookedBy })))
const clashes = computed(() => findClashes(slots.value, known.value, now.value))
const serverErrors = ref<Record<number, string>>({})
const problemCount = computed(() => slots.value.filter((_, i) => clashes.value[i] || serverErrors.value[i]).length)
const created = ref<OrgBookingsBookingResponse[]>([])
let errorToastId: string | number | undefined

watch(slots, () => {
  serverErrors.value = {}
})

const state = reactive({
  title: '',
  contactName: '',
  contactPhone: '',
  description: '',
})

// Default the point of contact to the caller, without overwriting anything already entered
whenever(org, (value) => {
  if (!state.contactName) {
    state.contactName = value.me.displayName
  }
  if (!state.contactPhone && value.me.phone) {
    state.contactPhone = value.me.phone
  }
}, { immediate: true, once: true })

function removeSlot(index: number) {
  const slot = slots.value[index]
  if (slot) basket.remove([slot.id])
}

function removeProblemSlots() {
  basket.remove(slots.value.filter((_, i) => clashes.value[i] || serverErrors.value[i]).map(s => s.id))
}

function validate(values: typeof state): FormError[] {
  const errors: FormError[] = []
  if (!values.title.trim()) {
    errors.push({ name: 'title', message: 'Title is required.' })
  }
  else if (values.title.length > 100) {
    errors.push({ name: 'title', message: 'Title must be 100 characters or fewer.' })
  }

  if (!values.contactName.trim()) {
    errors.push({ name: 'contactName', message: 'Point of contact is required.' })
  }

  if (!values.contactPhone.trim()) {
    errors.push({ name: 'contactPhone', message: 'Phone number is required.' })
  }

  return errors
}

const { mutate: create, isPending: creating } = usePostOrgBookings()

function onSubmit() {
  const submitted = slots.value
  if (!submitted.length || problemCount.value) return

  if (errorToastId !== undefined) {
    toast.dismiss(errorToastId)
    errorToastId = undefined
  }

  create({
    path: { slug: slug.value },
    body: {
      title: state.title.trim(),
      contactName: state.contactName.trim(),
      contactPhone: state.contactPhone.trim(),
      description: state.description.trim() || null,
      slots: submitted.map(slot => ({ facilityId: slot.facilityId, startDateTime: slot.start, endDateTime: slot.end })),
    },
  }, {
    onError(error) {
      // A rejected batch usually means someone else booked first, so what was read is out of date
      invalidateBookings(slug.value)
      const problem = getProblemDetails(error)
      const slotErrors: Record<number, string> = {}
      const otherErrors: string[] = []
      for (const err of problem?.errors ?? []) {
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
      errorToastId = toast.error(submitted.length > 1 && count ? 'Bookings could not be completed' : 'Unable to create booking', {
        description: submitted.length > 1 && count
          ? `${count} ${count === 1 ? 'slot is' : 'slots are'} unavailable. Remove ${count === 1 ? 'it' : 'them'} and try again.`
          : Object.values(slotErrors)[0] ?? otherErrors[0] ?? (getErrorStatus(error) === 429 ? 'Please wait a moment and try again.' : undefined),
      })
    },
    async onSuccess(result) {
      basket.remove(submitted.map(s => s.id))
      await invalidateBookings(slug.value)

      const first = result[0]
      if (result.length === 1 && first) {
        toast.success('Booking created', { description: `${first.facilityName} is booked.` })
        await router.push(path('bookings', first.id))
        return
      }

      created.value = result
      toast.success(`${result.length} bookings created`)
    },
  })
}

// Straight to what there is to say about it, without scrolling what is being booked out of view on a small screen
const titleInput = useTemplateRef<{ $el: HTMLInputElement }>('titleInput')
onMounted(() => titleInput.value?.$el.focus({ preventScroll: true }))

const describe = (slot: { start: Date, end: Date }) => describeSlot(slot, df.value, tf.value, timeZone.value)
</script>

<template>
  <AppPage>
    <template #title>
      <AppBreadcrumb
        :items="[
          { label: 'Book a space', to: path('book') },
          { label: created.length ? 'Done' : 'Confirm' },
        ]"
      />
    </template>

    <Empty v-if="!created.length && !slots.length">
      <EmptyHeader>
        <EmptyMedia variant="icon">
          <Icon name="lucide:calendar-x" />
        </EmptyMedia>
        <EmptyTitle>No time slot selected</EmptyTitle>
        <EmptyDescription>Pick a facility and a time first.</EmptyDescription>
      </EmptyHeader>
      <EmptyContent>
        <Button as-child>
          <NuxtLink :to="path('book')">Pick a time</NuxtLink>
        </Button>
      </EmptyContent>
    </Empty>

    <div
      v-else
      :class="created.length ? 'max-w-3xl' : 'max-w-6xl'"
      class="w-full"
    >
      <template v-if="created.length">
        <h2 class="type-display text-3xl sm:text-4xl">
          {{ created.length }} bookings created
        </h2>
        <p class="mt-2 text-muted-foreground">
          Subscribed members receive a single summary notification for this batch.
        </p>

        <ul class="mt-6 divide-y divide-border border-2 border-ink bg-card">
          <li
            v-for="booking in created"
            :key="booking.id"
          >
            <NuxtLink
              :to="path('bookings', booking.id)"
              class="flex items-center gap-3 px-4 py-3 -outline-offset-2 hover:bg-accent"
            >
              <span class="flex min-w-0 flex-1 flex-wrap gap-x-4 text-sm">
                <span class="w-full truncate font-semibold sm:w-52">{{ booking.facilityName }}</span>
                <span class="flex flex-wrap gap-x-3 text-muted-foreground tabular-nums">
                  <span>{{ describe({ start: booking.startDateTime, end: booking.endDateTime }).date }}</span>
                  <span>{{ describe({ start: booking.startDateTime, end: booking.endDateTime }).time }}</span>
                </span>
              </span>
              <Icon
                name="lucide:chevron-right"
                class="size-4 shrink-0"
              />
            </NuxtLink>
          </li>
        </ul>

        <div class="mt-6 flex flex-wrap gap-4">
          <Button as-child>
            <NuxtLink :to="path('book')">
              <Icon name="lucide:calendar-plus" />
              Make another booking
            </NuxtLink>
          </Button>
          <Button
            variant="outline"
            as-child
          >
            <NuxtLink :to="path()">View all bookings</NuxtLink>
          </Button>
        </div>
      </template>

      <AppForm
        v-else
        :state="state"
        :validate="validate"
        class="grid items-start gap-6 xl:grid-cols-[minmax(0,5fr)_minmax(0,6fr)] xl:gap-8"
        @submit="onSubmit"
      >
        <section class="space-y-3">
          <div class="flex flex-wrap items-center justify-between gap-3">
            <h2 class="type-title text-xl">
              {{ slots.length === 1 ? 'Confirm your booking' : `Confirm ${slots.length} bookings` }}
            </h2>
            <Button
              variant="secondary"
              size="sm"
              as-child
            >
              <NuxtLink :to="path('book')">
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
            <TenantSlotList
              :slots="slots"
              :facilities="facilityNames"
              :clashes="clashes"
              :errors="serverErrors"
              :headline="slots.length === 1"
              removable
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
              {{ slots.length === 1 ? 'This slot cannot be booked.' : `${problemCount} ${problemCount === 1 ? 'slot is' : 'slots are'} unavailable.` }}
            </AlertTitle>
            <AlertDescription>
              <p>
                {{ slots.length === 1 ? 'Remove it and choose another time.' : 'Bookings are confirmed as a single batch. Please remove conflicting slots and try again.' }}
              </p>
              <Button
                variant="secondary"
                size="sm"
                class="mt-2"
                @click="removeProblemSlots"
              >
                {{ problemCount === 1 ? 'Remove slot' : 'Remove conflicting slots' }}
              </Button>
            </AlertDescription>
          </Alert>
        </section>

        <div class="grid gap-5 border-2 border-ink bg-card p-4 sm:grid-cols-2 sm:p-5">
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
              class="h-12 text-lg font-semibold md:text-lg"
            />
          </AppField>

          <AppField
            v-slot="{ control }"
            label="Point of contact"
            name="contactName"
            required
          >
            <Input
              v-bind="control"
              v-model="state.contactName"
              placeholder="Name or appointment"
            />
          </AppField>

          <AppField
            v-slot="{ control }"
            label="Phone number"
            name="contactPhone"
            required
          >
            <Input
              v-bind="control"
              v-model="state.contactPhone"
              type="tel"
              inputmode="tel"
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
              class="min-h-24"
            />
          </AppField>

          <Button
            type="submit"
            size="lg"
            class="me-1.5 sm:col-span-2 sm:justify-self-start sm:px-10"
            :loading="creating"
            :disabled="!!problemCount"
          >
            {{ slots.length === 1 ? 'Confirm' : `Confirm ${slots.length} bookings` }}
          </Button>
        </div>
      </AppForm>
    </div>
  </AppPage>
</template>
