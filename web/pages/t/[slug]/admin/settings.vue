<script setup lang="ts">
import type { FormError } from '~/lib/form'
import { useQueryClient } from '@tanstack/vue-query'
import { toast } from 'vue-sonner'
import { getMeQueryKey, getOrgExport, getOrgQueryKey, getOrgSettingsQueryKey, useGetOrgSettings, usePostTenantsDeletion, usePutOrgSettings } from '~/api'

definePageMeta({
  layout: 'tenant',
})

useHead({ title: 'Settings' })

const queryClient = useQueryClient()
const router = useRouter()
const { slug, path, isAdmin } = useTenant()
const pages = useTenantPages()
const { df } = useTenantFormatter()

const { data: settings, isPending, error } = useGetOrgSettings({ path: computed(() => ({ slug: slug.value })) }, { query: { enabled: isAdmin } })
const timeZones = knownTimeZones()
const slotOptions = [
  { label: '15 minutes', value: 15 },
  { label: '30 minutes', value: 30 },
  { label: '1 hour', value: 60 },
]

const form = useTemplateRef('form')
const state = reactive({
  name: '',
  timeZone: 'UTC',
  defaultCountryCode: '',
  slotMinutes: 30,
  requireApproval: false,
  stopClaims: false,
})

// What the form starts as, and goes back to once it is saved
function reset() {
  if (settings.value) {
    Object.assign(state, { ...settings.value, stopClaims: false })
  }
}
watch(settings, reset, { immediate: true })

function undo() {
  reset()
  form.value?.reset()
}

const dirty = computed(() => !!settings.value && (
  state.name !== settings.value.name
  || state.timeZone !== settings.value.timeZone
  || state.defaultCountryCode !== settings.value.defaultCountryCode
  || state.slotMinutes !== settings.value.slotMinutes
  || state.requireApproval !== settings.value.requireApproval
  || state.stopClaims
))

function validate(values: typeof state): FormError[] {
  const errors: FormError[] = []
  if (values.name.trim().length < 2 || values.name.trim().length > 100) {
    errors.push({ name: 'name', message: 'The name has to be between 2 and 100 characters.' })
  }

  if (!/^[0-9]{1,4}$/.test(values.defaultCountryCode)) {
    errors.push({ name: 'defaultCountryCode', message: 'The calling code is 1 to 4 digits, without a plus.' })
  }

  return errors
}

const { mutateAsync: save, isPending: saving } = usePutOrgSettings()

// A copy of everything of the organization, which is its own to have
const downloading = ref(false)
async function downloadCopy() {
  downloading.value = true
  try {
    downloadJson(`${slug.value}-data.json`, await getOrgExport({ path: { slug: slug.value } }).unwrap())
  }
  catch (e) {
    const tooMany = getErrorStatus(e) === 429
    toast.error(tooMany ? 'Too many tries' : 'Couldn\'t get the copy', { description: tooMany ? 'Wait a little, then try again.' : 'Try again in a moment.' })
  }
  finally {
    downloading.value = false
  }
}

// Deleting it, which is asked for by typing its address, and is not for good until some days later
const deleting = ref(false)
const confirmation = ref('')
const deleteProblem = ref<string>()
const { mutateAsync: requestDeletion, isPending: requestingDeletion } = usePostTenantsDeletion()
function askToDelete() {
  confirmation.value = ''
  deleteProblem.value = undefined
  deleting.value = true
}
function keepIt() {
  deleting.value = false
}

async function confirmDeletion() {
  deleteProblem.value = undefined
  try {
    const { deleteAfter } = await requestDeletion({ path: { slug: slug.value }, body: { confirm: confirmation.value } })
    // It can't be used from now, and what was known of it is not right any more
    await queryClient.invalidateQueries({ queryKey: getMeQueryKey() })
    await queryClient.invalidateQueries({ queryKey: getOrgQueryKey({ path: { slug: slug.value } }) })
    deleting.value = false
    toast.success('The organization is to be deleted', {
      description: deleteAfter ? `On ${df.value.format(deleteAfter)} at the earliest. Until then any admin can restore it.` : 'Until then any admin can restore it.',
    })
    await router.push('/orgs')
  }
  catch (e) {
    deleteProblem.value = getFieldErrors(e)[0]?.message ?? getErrorReasons(e)[0] ?? 'Couldn\'t do that. Try again.'
  }
}

async function submit() {
  try {
    const saved = await save({
      path: { slug: slug.value },
      body: {
        name: state.name.trim(),
        timeZone: state.timeZone,
        defaultCountryCode: state.defaultCountryCode.trim(),
        slotMinutes: state.slotMinutes,
        requireApproval: state.requireApproval,
        // Left out unless it is being turned off, as that is all that can be done to it
        claimingEnabled: state.stopClaims ? false : undefined,
      },
    })
    queryClient.setQueryData(getOrgSettingsQueryKey({ path: { slug: slug.value } }), saved)
    await queryClient.invalidateQueries({ queryKey: getOrgQueryKey({ path: { slug: slug.value } }) })
    undo()
    toast.success('Saved')
  }
  catch (e) {
    const fields = getFieldErrors(e)
    if (fields.length) {
      form.value?.setErrors(fields)
    }
    else {
      toast.error('Couldn\'t save', { description: getErrorReasons(e)[0] ?? 'Something went wrong. Try again.' })
    }
  }
}
</script>

<template>
  <TenantAdminGate>
    <AppPage :tabs="pages.settings.value">
      <!-- Beside the title, as they are for the whole form, which is longer than a phone -->
      <template
        v-if="settings"
        #actions
      >
        <Button
          variant="ghost"
          :disabled="!dirty || saving"
          @click="undo"
        >
          Undo
        </Button>
        <Button
          type="submit"
          form="settings"
          :loading="saving"
          :disabled="!dirty"
        >
          <Icon name="lucide:save" />
          Save
        </Button>
      </template>

      <div class="max-w-3xl space-y-6 2xl:max-w-none">
        <Alert
          v-if="error"
          variant="destructive"
        >
          <Icon name="lucide:circle-alert" />
          <AlertTitle>Couldn't load settings</AlertTitle>
          <AlertDescription>{{ getErrorReasons(error)[0] ?? 'Please try again in a moment.' }}</AlertDescription>
        </Alert>

        <div
          v-else-if="isPending"
          class="flex justify-center py-6"
        >
          <Spinner class="size-6" />
        </div>

        <AppForm
          v-else
          id="settings"
          ref="form"
          :state="state"
          :validate="validate"
          class="grid items-start gap-6 2xl:grid-cols-2"
          @submit="submit"
        >
          <section class="space-y-2">
            <h2 class="type-title text-lg">
              The organization
            </h2>
            <div class="divide-y divide-border border-2 border-ink bg-card">
              <AppField
                v-slot="{ control }"
                label="Name"
                name="name"
                required
                class="setting"
              >
                <Input
                  v-bind="control"
                  v-model="state.name"
                  autocomplete="organization"
                />
              </AppField>

              <AppField
                v-slot="{ control }"
                label="Address"
                description="This address cannot be changed once created. Links and integrations use this path."
                class="setting"
              >
                <Input
                  v-bind="control"
                  :model-value="path()"
                  readonly
                  disabled
                />
              </AppField>

              <AppField
                v-slot="{ control }"
                label="Time zone"
                name="timeZone"
                description="New bookings use this time zone. Existing bookings keep their original times."
                class="setting"
              >
                <AppPicker
                  v-bind="control"
                  v-model="state.timeZone"
                  :items="timeZones"
                />
              </AppField>

              <AppField
                v-slot="{ control }"
                label="Calling code"
                name="defaultCountryCode"
                description="Used for phone numbers entered without a country code."
                class="setting"
              >
                <div class="relative">
                  <span
                    class="pointer-events-none absolute top-1/2 left-3 -translate-y-1/2 text-sm text-muted-foreground"
                    aria-hidden="true"
                  >+</span>
                  <Input
                    v-bind="control"
                    v-model="state.defaultCountryCode"
                    class="pl-7 tabular-nums"
                    inputmode="numeric"
                  />
                </div>
              </AppField>
            </div>
          </section>

          <section class="space-y-2">
            <h2 class="type-title text-lg">
              Bookings and people
            </h2>
            <div class="divide-y divide-border border-2 border-ink bg-card">
              <AppField
                v-slot="{ control }"
                label="Shortest booking"
                name="slotMinutes"
                description="Bookings will start and end on this interval."
                class="setting"
              >
                <Select v-model="state.slotMinutes">
                  <SelectTrigger v-bind="control">
                    <SelectValue />
                  </SelectTrigger>
                  <SelectContent>
                    <SelectItem
                      v-for="option in slotOptions"
                      :key="option.value"
                      :value="option.value"
                    >
                      {{ option.label }}
                    </SelectItem>
                  </SelectContent>
                </Select>
              </AppField>

              <AppField
                v-slot="{ control }"
                label="An admin lets people in"
                name="requireApproval"
                description="Members who join using an invite link must be approved by an admin before they can book."
                class="setting"
              >
                <div>
                  <Switch
                    v-bind="control"
                    v-model="state.requireApproval"
                  />
                </div>
              </AppField>

              <AppField
                v-if="settings?.claimingEnabled"
                v-slot="{ control }"
                label="Stop claims from the previous version"
                name="stopClaims"
                description="Turn this on to stop claims from the previous version once existing members have claimed their accounts. You cannot turn it back off."
                class="setting"
              >
                <div>
                  <Switch
                    v-bind="control"
                    v-model="state.stopClaims"
                  />
                </div>
              </AppField>
              <p
                v-else
                class="p-4 text-sm text-muted-foreground"
              >
                People can no longer claim a place from the previous version.
              </p>
            </div>
          </section>
        </AppForm>

        <template v-if="settings">
          <TenantCalendarConnection />

          <section class="space-y-2">
            <h2 class="type-title text-lg">
              Export data
            </h2>
            <div class="flex flex-wrap items-center justify-between gap-x-8 gap-y-4 border-2 border-ink bg-card p-4 pe-5">
              <p class="max-w-sm text-sm text-muted-foreground">
                Download all members, bookings, and audit records as a JSON file.
              </p>
              <Button
                variant="outline"
                :loading="downloading"
                @click="downloadCopy"
              >
                <Icon name="lucide:download" />
                Download a copy
              </Button>
            </div>
          </section>

          <!-- Set apart from the rest, as it is the one thing here that puts everybody out -->
          <section class="mt-16 space-y-2">
            <h2 class="type-title text-lg">
              Delete this organization
            </h2>
            <div class="space-y-4 border-2 border-destructive bg-card p-4">
              <p class="text-sm">
                Suspends access and disables invite links immediately. The organization will be permanently removed after a grace period, during which any admin can restore it.
              </p>
              <Button
                variant="destructive"
                @click="askToDelete"
              >
                <Icon name="lucide:trash-2" />
                Delete this organization
              </Button>
            </div>
          </section>
        </template>
      </div>
    </AppPage>

    <Dialog v-model:open="deleting">
      <DialogContent>
        <DialogHeader>
          <DialogTitle>Delete this organization?</DialogTitle>
          <DialogDescription>Nobody will be able to access the organization. Any admin can restore it before the grace period ends.</DialogDescription>
        </DialogHeader>

        <form
          class="space-y-5"
          @submit.prevent="confirmDeletion"
        >
          <Alert
            v-if="deleteProblem"
            variant="destructive"
          >
            <Icon name="lucide:circle-alert" />
            <AlertDescription>{{ deleteProblem }}</AlertDescription>
          </Alert>

          <AppField
            v-slot="{ control }"
            :label="`Type ${slug} to confirm`"
          >
            <Input
              v-bind="control"
              v-model="confirmation"
              autocomplete="off"
              autocapitalize="none"
              spellcheck="false"
              :aria-label="`The address of the organization: type ${slug} to confirm`"
            />
          </AppField>

          <DialogFooter>
            <Button
              type="submit"
              variant="destructive"
              :disabled="confirmation !== slug"
              :loading="requestingDeletion"
            >
              Delete the organization
            </Button>
            <Button
              variant="ghost"
              @click="keepIt"
            >
              Keep it
            </Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  </TenantAdminGate>
</template>

<style scoped>
/* A setting: what it is and what it does on the left, and what it is set to on the right, under each other on a phone */
.setting {
  padding: 1rem;
}

@media (width >= 40rem) {
  .setting {
    display: grid;
    grid-template-columns: minmax(0, 1fr) 18rem;
    gap: 0.25rem 2rem;
    align-items: center;
  }

  .setting :deep(> *) {
    grid-column: 2;
    grid-row: 1;
  }

  .setting:has(> [data-slot="field-description"]) :deep(> *) {
    grid-row: 1 / span 2;
  }

  .setting :deep(> [data-slot="field-label"]) {
    grid-column: 1;
    grid-row: 1;
  }

  .setting :deep(> [data-slot="field-description"]) {
    grid-column: 1;
    grid-row: 2;
    margin: 0;
  }

  .setting :deep(> [data-slot="field-error"]) {
    grid-column: 2;
    grid-row: 3;
  }
}
</style>
