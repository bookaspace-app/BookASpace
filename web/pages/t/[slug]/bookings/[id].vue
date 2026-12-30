<script setup lang="ts">
import type { FormError } from '~/lib/form'
import { toast } from 'vue-sonner'
import { useGetOrgBookingsById, useDeleteOrgBookingsById, usePutOrgBookingsById } from '~/api'
import { describeSlot } from '~/lib/slots'

definePageMeta({
  layout: 'tenant',
})

useHead({ title: 'Booking' })

const route = useRoute()
const router = useRouter()
const invalidateBookings = useInvalidateBookings()
const { slug, org, timeZone, path } = useTenant()
const { df, tf } = useTenantFormatter()

const id = computed(() => String(route.params.id))
const { data: booking, isPending, error } = useGetOrgBookingsById(
  { path: computed(() => ({ slug: slug.value, id: id.value })) },
  { query: { retry: false } },
)

const now = useNow({ interval: 30_000 })
const isOver = computed(() => !!booking.value && booking.value.endDateTime <= now.value)
const isMine = computed(() => booking.value?.bookedBy.memberId === org.value?.me.memberId)
const hasStarted = computed(() => !!booking.value && booking.value.startDateTime <= now.value)

const editing = ref(false)
const form = useTemplateRef('form')
const state = reactive({ title: '', description: '', contactName: '', contactPhone: '', start: '', end: '' })
const problems = ref<string[]>([])

function startEditing() {
  const b = booking.value
  if (!b) {
    return
  }

  Object.assign(state, {
    title: b.title,
    description: b.description ?? '',
    contactName: b.contactName ?? '',
    contactPhone: b.contactPhone ?? '',
    start: toLocalInput(b.startDateTime, timeZone.value),
    end: toLocalInput(b.endDateTime, timeZone.value),
  })
  problems.value = []
  editing.value = true
  focusNext('#main form input')
}

const { mutateAsync: save, isPending: saving } = usePutOrgBookingsById()

function validate(values: typeof state): FormError[] {
  return values.title.trim() ? [] : [{ name: 'title', message: 'Title is required.' }]
}

const fields = new Set(['title', 'description', 'contactName', 'contactPhone', 'startDateTime', 'endDateTime'])
async function submit() {
  const b = booking.value
  if (!b) {
    return
  }

  problems.value = []
  const start = fromLocalInput(state.start, timeZone.value)
  const end = fromLocalInput(state.end, timeZone.value)
  const moved = !!start && !!end && (start.getTime() !== b.startDateTime.getTime() || end.getTime() !== b.endDateTime.getTime())

  try {
    await save({
      path: { slug: slug.value, id: b.id },
      body: {
        title: state.title,
        description: state.description || null,
        contactName: state.contactName || null,
        contactPhone: state.contactPhone || null,
        startDateTime: moved ? start : null,
        endDateTime: moved ? end : null,
      },
    })
    await invalidateBookings(slug.value)
    stopEditing()
    toast.success('Saved', { duration: 3000 })
  }
  catch (e) {
    const onFields = getFieldErrors(e).filter(p => fields.has(p.name))
    if (onFields.length) {
      form.value?.setErrors(onFields)
    }

    // What isn't about a field is said by itself
    const reasons = getErrorReasons(e).filter(reason => !onFields.some(p => p.message === reason))
    problems.value = reasons.length || onFields.length ? reasons : [getErrorStatus(e) === 403 ? 'You can only edit bookings made by you or your team.' : 'Couldn\'t save changes. Please try again.']
  }
}

const cancelling = ref(false)

function askToCancel() {
  cancelling.value = true
}

function keep() {
  cancelling.value = false
}

function stopEditing() {
  editing.value = false
  focusNext('#edit-booking')
}
const { mutateAsync: cancel, isPending: cancelPending } = useDeleteOrgBookingsById()

async function cancelBooking() {
  const b = booking.value
  if (!b) {
    return
  }

  try {
    await cancel({ path: { slug: slug.value, id: b.id } })
    await invalidateBookings(slug.value)
    toast.success('Booking cancelled', { duration: 3000 })
    await router.push(path())
  }
  catch {
    toast.error('Couldn\'t cancel booking', { description: 'This booking may have already been cancelled.' })
    cancelling.value = false
    await invalidateBookings(slug.value)
  }
}

const when = computed(() => {
  const b = booking.value
  return b && describeSlot({ start: b.startDateTime, end: b.endDateTime }, df.value, tf.value, timeZone.value)
})

const details = computed(() => {
  const b = booking.value
  if (!b) {
    return []
  }

  return [
    { label: 'Description', value: b.description },
    { label: 'Point of contact', value: [b.contactName, b.contactPhone].filter(Boolean).join(', ') },
    { label: 'Booked by', value: b.bookedBy.displayName },
    { label: 'Last changed by', value: b.updatedBy?.displayName },
  ].filter(d => d.value)
})
</script>

<template>
  <AppPage>
    <template #title>
      <AppBreadcrumb
        :items="[
          { label: 'Bookings', to: path() },
          { label: 'Booking' },
        ]"
      />
    </template>

    <div
      v-if="isPending"
      class="max-w-3xl space-y-4"
    >
      <Skeleton class="h-24 w-full" />
      <Skeleton class="h-52 w-full" />
    </div>

    <Empty v-else-if="error || !booking">
      <EmptyHeader>
        <EmptyMedia variant="icon">
          <Icon name="lucide:calendar-x" />
        </EmptyMedia>
        <EmptyTitle>Booking not found</EmptyTitle>
        <EmptyDescription>This booking may have been cancelled or belongs to another organization.</EmptyDescription>
      </EmptyHeader>
      <EmptyContent>
        <Button
          variant="outline"
          as-child
        >
          <NuxtLink :to="path()">All bookings</NuxtLink>
        </Button>
      </EmptyContent>
    </Empty>

    <div
      v-else
      class="max-w-3xl space-y-4"
    >
      <!-- What it is, where and when, with a side in the colour it has on the timeline -->
      <div class="flex border-2 border-ink bg-card">
        <div
          class="w-3 shrink-0 border-e-2 border-ink"
          :class="isMine ? 'bg-ink' : 'bg-secondary'"
        />
        <div class="min-w-0 p-4 sm:p-5">
          <h2 class="type-display text-2xl wrap-anywhere sm:text-3xl">
            {{ booking.title }}
          </h2>
          <p class="type-title mt-2 flex flex-wrap items-center gap-x-4 gap-y-1 text-base tabular-nums sm:text-lg">
            <span>{{ booking.facilityName }}</span>
            <span>{{ when?.date }}</span>
            <span>{{ when?.time }}</span>
            <Badge
              v-if="hasStarted"
              :variant="isOver ? 'outline' : 'default'"
            >
              {{ isOver ? 'Completed' : 'In progress' }}
            </Badge>
          </p>
        </div>
      </div>

      <template v-if="!editing">
        <dl class="divide-y divide-border border-2 border-ink bg-card text-sm">
          <div
            v-for="detail in details"
            :key="detail.label"
            class="grid gap-x-4 px-4 py-3 sm:grid-cols-[10rem_minmax(0,1fr)]"
          >
            <dt class="text-muted-foreground">
              {{ detail.label }}
            </dt>
            <dd class="font-semibold whitespace-pre-line wrap-anywhere">
              {{ detail.value }}
            </dd>
          </div>
        </dl>

        <div
          v-if="booking.canManage"
          class="flex flex-wrap gap-4"
        >
          <Button
            id="edit-booking"
            @click="startEditing"
          >
            <Icon name="lucide:pencil" />
            Edit
          </Button>
          <Button
            variant="outline"
            @click="askToCancel"
          >
            <Icon name="lucide:calendar-x" />
            Cancel booking
          </Button>
        </div>
        <p
          v-else
          class="text-sm text-muted-foreground"
        >
          Only {{ booking.bookedBy.displayName }}, their team and admins can change this.
        </p>
      </template>

      <Card v-else>
        <CardHeader>
          <CardTitle>Edit booking</CardTitle>
        </CardHeader>
        <CardContent>
          <AppForm
            ref="form"
            :state="state"
            :validate="validate"
            class="grid gap-5 sm:grid-cols-2"
            @submit="submit"
          >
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
                maxlength="100"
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
                maxlength="2000"
              />
            </AppField>

            <AppField
              v-slot="{ control }"
              label="Point of contact"
              name="contactName"
            >
              <Input
                v-bind="control"
                v-model="state.contactName"
                maxlength="200"
              />
            </AppField>
            <AppField
              v-slot="{ control }"
              label="Phone number"
              name="contactPhone"
            >
              <Input
                v-bind="control"
                v-model="state.contactPhone"
                maxlength="32"
                inputmode="tel"
              />
            </AppField>

            <p
              v-if="hasStarted"
              class="-mb-2 text-sm text-muted-foreground sm:col-span-2"
            >
              {{ isOver ? 'This booking has ended and its time can no longer be changed.' : 'This booking has started. You can only modify the end time.' }}
            </p>
            <AppField
              v-slot="{ control }"
              label="Starts"
              name="startDateTime"
            >
              <Input
                v-bind="control"
                v-model="state.start"
                type="datetime-local"
                class="tabular-nums"
                :step="(org?.slotMinutes ?? 30) * 60"
                :disabled="hasStarted"
              />
            </AppField>
            <AppField
              v-slot="{ control }"
              label="Ends"
              name="endDateTime"
            >
              <Input
                v-bind="control"
                v-model="state.end"
                type="datetime-local"
                class="tabular-nums"
                :step="(org?.slotMinutes ?? 30) * 60"
                :disabled="isOver"
              />
            </AppField>

            <Alert
              v-if="problems.length"
              variant="destructive"
              class="sm:col-span-2"
            >
              <Icon name="lucide:circle-alert" />
              <AlertTitle>Couldn't save changes</AlertTitle>
              <AlertDescription>
                <p
                  v-for="problem in problems"
                  :key="problem"
                >
                  {{ problem }}
                </p>
              </AlertDescription>
            </Alert>

            <div class="flex gap-3 sm:col-span-2">
              <Button
                type="submit"
                :loading="saving"
              >
                Save
              </Button>
              <Button
                variant="ghost"
                @click="stopEditing"
              >
                Cancel
              </Button>
            </div>
          </AppForm>
        </CardContent>
      </Card>
    </div>

    <Dialog v-model:open="cancelling">
      <DialogContent>
        <DialogHeader>
          <DialogTitle>Cancel this booking?</DialogTitle>
          <DialogDescription>The time slot will be released for others to book. Anyone notified of this booking will be told it was cancelled.</DialogDescription>
        </DialogHeader>
        <DialogFooter>
          <Button
            variant="destructive"
            :loading="cancelPending"
            @click="cancelBooking"
          >
            Cancel booking
          </Button>
          <Button
            variant="ghost"
            @click="keep"
          >
            Keep booking
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </AppPage>
</template>
