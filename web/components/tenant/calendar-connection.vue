<script setup lang="ts">
import type { FormError } from '~/lib/form'
import { useQuery, useQueryClient } from '@tanstack/vue-query'
import { toast } from 'vue-sonner'
import type { OrgCalendar } from '~/composables/orgCalendar'

const queryClient = useQueryClient()
const { slug, isAdmin } = useTenant()
const { dtf } = useTenantFormatter()

const queryKey = computed(() => ['org-calendar', slug.value] as const)
const { data: calendar, isPending, error } = useQuery({
  queryKey,
  queryFn: () => getOrgCalendar(slug.value),
  enabled: isAdmin,
})

const replacing = ref(false)
watch(() => calendar.value?.status, (status) => {
  if (status !== 'Pending') {
    replacing.value = false
  }
})

const connect = reactive({ calendarId: '' })
const confirm = reactive({ code: '' })
const connectForm = useTemplateRef('connectForm')
const confirmForm = useTemplateRef('confirmForm')
const starting = ref(false)
const confirming = ref(false)
const stopping = ref(false)

const showCode = computed(() => calendar.value?.status === 'Pending' && !replacing.value)
const showConnect = computed(() => !!calendar.value && !showCode.value && calendar.value.status !== 'Active')
const connected = computed(() => calendar.value?.status === 'Active')

function remember(next: OrgCalendar) {
  queryClient.setQueryData(queryKey.value, next)
  connect.calendarId = ''
  confirm.code = ''
  replacing.value = false
}

function complain(title: string, e: unknown, setErrors?: (errors: FormError[]) => void) {
  const fields = getFieldErrors(e)
  if (fields.length && setErrors) {
    setErrors(fields)
  }
  else {
    toast.error(title, { description: getErrorReasons(e)[0] ?? 'Try again in a moment.' })
  }
}

function validateCalendar(values: typeof connect): FormError[] {
  const id = values.calendarId.trim()
  if (id.length < 1 || id.length > 256 || /[\s/?#]/.test(id) || id.toLowerCase() === 'primary') {
    return [{ name: 'calendarId', message: 'Enter the calendar\'s full ID, up to 256 characters. "primary" doesn\'t work here.' }]
  }

  return []
}

function validateCode(values: typeof confirm): FormError[] {
  if (values.code.trim().length < 1) {
    return [{ name: 'code', message: 'Enter the code from the calendar.' }]
  }

  return []
}

function until(value: OrgCalendar['verificationExpiresAt']) {
  if (!value) {
    return ''
  }

  const date = value instanceof Date ? value : new Date(value)
  return dtf.value.format(date)
}

async function start() {
  starting.value = true
  try {
    remember(await startOrgCalendar(slug.value, connect.calendarId.trim()))
    toast.success('We added an event with a code to your calendar')
  }
  catch (e) {
    complain('Couldn\'t connect the calendar', e, errors => connectForm.value?.setErrors(errors))
  }
  finally {
    starting.value = false
  }
}

async function submitCode() {
  confirming.value = true
  try {
    remember(await confirmOrgCalendar(slug.value, confirm.code.trim()))
    toast.success('Google Calendar connected', { description: 'Bookings now sync to it.' })
  }
  catch (e) {
    complain('That code wasn\'t accepted', e, errors => confirmForm.value?.setErrors(errors))
  }
  finally {
    confirming.value = false
  }
}

async function stop() {
  stopping.value = true
  try {
    await deleteOrgCalendar(slug.value)
    remember({
      status: 'None',
      calendarId: null,
      lastError: null,
      verificationExpiresAt: null,
      serviceAccountEmail: calendar.value?.serviceAccountEmail ?? null,
    })
    toast.success('Google Calendar disconnected')
  }
  catch (e) {
    complain('Couldn\'t disconnect the calendar', e)
  }
  finally {
    stopping.value = false
  }
}
</script>

<template>
  <section class="space-y-2">
    <h2 class="type-title text-lg">
      Google Calendar
    </h2>

    <div class="space-y-4">
      <p class="text-sm text-muted-foreground">
        Show bookings in a Google Calendar. Changes made in Google Calendar do not come back to Book A Space.
      </p>

      <div class="space-y-5">
        <Alert
          v-if="error"
          variant="destructive"
        >
          <Icon name="lucide:circle-alert" />
          <AlertTitle>Couldn't load the calendar settings</AlertTitle>
          <AlertDescription>{{ getErrorReasons(error)[0] ?? 'Try again in a moment.' }}</AlertDescription>
        </Alert>

        <div
          v-else-if="isPending"
          class="flex items-center gap-2 text-sm text-muted-foreground"
        >
          <Spinner />
          Loading calendar settings...
        </div>

        <template v-else-if="calendar">
          <Alert
            v-if="calendar.status === 'Failed'"
            variant="destructive"
          >
            <Icon name="lucide:circle-alert" />
            <AlertTitle>Sync paused</AlertTitle>
            <AlertDescription>{{ calendar.lastError || 'Check that Book A Space has permission to edit the calendar, then connect it again.' }}</AlertDescription>
          </Alert>

          <div
            v-if="connected"
            class="flex flex-wrap items-center justify-between gap-x-8 gap-y-4 pe-1"
          >
            <div class="min-w-0 space-y-1 text-sm">
              <p>
                Bookings sync to <span class="font-semibold wrap-anywhere">{{ calendar.calendarId }}</span>.
              </p>
              <p class="text-muted-foreground">
                If you disconnect, events already in Google Calendar stay there.
              </p>
            </div>
            <Button
              variant="outline"
              :loading="stopping"
              @click="stop"
            >
              <Icon name="lucide:calendar-x" />
              Disconnect
            </Button>
          </div>

          <AppForm
            v-else-if="showCode"
            ref="confirmForm"
            :state="confirm"
            :validate="validateCode"
            class="space-y-5"
            @submit="submitCode"
          >
            <p class="text-sm">
              Find the event whose title starts with "BookASpace" in <span class="font-semibold wrap-anywhere">{{ calendar.calendarId }}</span>, and enter the code from that title.
              <template v-if="until(calendar.verificationExpiresAt)">
                The code expires {{ until(calendar.verificationExpiresAt) }}.
              </template>
            </p>
            <AppField
              v-slot="{ control }"
              label="Code"
              name="code"
              required
              class="sm:max-w-56"
            >
              <Input
                v-bind="control"
                v-model="confirm.code"
                autocomplete="off"
                autocapitalize="none"
                spellcheck="false"
              />
            </AppField>
            <div class="flex flex-wrap gap-3">
              <Button
                type="submit"
                variant="outline"
                :loading="confirming"
              >
                <Icon name="lucide:check" />
                Confirm code
              </Button>
              <Button
                variant="ghost"
                :disabled="confirming"
                @click="replacing = true"
              >
                Use a different calendar
              </Button>
              <Button
                variant="ghost"
                :loading="stopping"
                :disabled="confirming"
                @click="stop"
              >
                Cancel
              </Button>
            </div>
          </AppForm>

          <AppForm
            v-else-if="showConnect"
            ref="connectForm"
            :state="connect"
            :validate="validateCalendar"
            class="space-y-5"
            @submit="start"
          >
            <p class="text-sm">
              Share your Google Calendar with
              <span
                v-if="calendar.serviceAccountEmail"
                class="font-semibold wrap-anywhere"
              >{{ calendar.serviceAccountEmail }}</span>
              <template v-else>
                the service account
              </template>
              and give it permission to "Make changes to events".
            </p>
            <AppField
              v-slot="{ control }"
              label="Calendar ID"
              name="calendarId"
              description="In Google Calendar, open the calendar's settings and copy the ID under 'Integrate calendar'. It usually ends with @group.calendar.google.com."
              required
            >
              <Input
                v-bind="control"
                v-model="connect.calendarId"
                autocomplete="off"
                autocapitalize="none"
                spellcheck="false"
              />
            </AppField>
            <div class="flex flex-wrap gap-3">
              <!-- Not the orange, which is for saving the settings above -->
              <Button
                type="submit"
                variant="outline"
                :loading="starting"
              >
                <Icon name="lucide:calendar-plus" />
                Connect calendar
              </Button>
              <Button
                v-if="calendar.status === 'Pending'"
                variant="ghost"
                :disabled="starting"
                @click="replacing = false"
              >
                Back to the code
              </Button>
              <Button
                v-if="calendar.status === 'Failed' || calendar.status === 'Disabled'"
                variant="ghost"
                :loading="stopping"
                :disabled="starting"
                @click="stop"
              >
                Disconnect
              </Button>
            </div>
          </AppForm>
        </template>
      </div>
    </div>
  </section>
</template>
