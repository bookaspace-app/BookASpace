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
    return [{ name: 'calendarId', message: 'The calendar id is the address of the calendar, up to 256 characters, and not primary.' }]
  }

  return []
}

function validateCode(values: typeof confirm): FormError[] {
  if (values.code.trim().length < 1) {
    return [{ name: 'code', message: 'Type the code from the calendar.' }]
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
    toast.success('Look on the calendar for the code')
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
    toast.success('The calendar is connected', { description: 'Bookings are copied to it.' })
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
    toast.success('Stopped copying to the calendar')
  }
  catch (e) {
    complain('Could not disconnect calendar', e)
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

    <div class="divide-y divide-border border-2 border-ink bg-card">
      <p class="p-4 text-sm text-muted-foreground">
        Sync bookings to a Google Calendar. Changes you make in Google Calendar won't sync back to BookASpace.
      </p>

      <div class="space-y-5 p-4">
        <Alert
          v-if="error"
          variant="destructive"
        >
          <Icon name="lucide:circle-alert" />
          <AlertTitle>Couldn't load calendar settings</AlertTitle>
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
            <AlertDescription>{{ calendar.lastError || 'Sync failed. Check that BookASpace has permission to edit the calendar, then reconnect.' }}</AlertDescription>
          </Alert>

          <div
            v-if="connected"
            class="flex flex-wrap items-center justify-between gap-x-8 gap-y-4 pe-1"
          >
            <div class="min-w-0 space-y-1 text-sm">
              <p>
                Bookings are synced to <span class="font-semibold wrap-anywhere">{{ calendar.calendarId }}</span>.
              </p>
              <p class="text-muted-foreground">
                Events already synced will stay on your Google Calendar.
              </p>
            </div>
            <Button
              variant="outline"
              :loading="stopping"
              @click="stop"
            >
              <Icon name="lucide:calendar-x" />
              Stop copying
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
              Look for an event starting with "BookASpace" in <span class="font-semibold wrap-anywhere">{{ calendar.calendarId }}</span>, and enter the code from its title here.
              <template v-if="until(calendar.verificationExpiresAt)">
                Code expires {{ until(calendar.verificationExpiresAt) }}.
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
                Confirm the code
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
              label="Calendar id"
              name="calendarId"
              description="In Google Calendar settings, copy the Calendar ID under 'Integrate calendar'. It usually ends with @group.calendar.google.com."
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
                Connect the calendar
              </Button>
              <Button
                v-if="calendar.status === 'Pending'"
                variant="ghost"
                :disabled="starting"
                @click="replacing = false"
              >
                Back to verification
              </Button>
              <Button
                v-if="calendar.status === 'Failed' || calendar.status === 'Disabled'"
                variant="ghost"
                :loading="stopping"
                :disabled="starting"
                @click="stop"
              >
                Stop copying
              </Button>
            </div>
          </AppForm>
        </template>
      </div>
    </div>
  </section>
</template>
