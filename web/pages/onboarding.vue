<script setup lang="ts">
import type { FormError } from '~/lib/form'
import { useQueryClient } from '@tanstack/vue-query'
import { toast } from 'vue-sonner'
import { getMeQueryKey, usePostTenants } from '~/api'

definePageMeta({
  layout: 'account',
})

useHead({ title: 'Get started' })

const queryClient = useQueryClient()
const router = useRouter()
const lastOrganization = useLocalStorage<string | null>('bookaspace:last-organization', null)

const timeZones = knownTimeZones()
const browserTimeZone = Intl.DateTimeFormat().resolvedOptions().timeZone
const state = reactive({
  name: '',
  slug: '',
  timeZone: timeZones.includes(browserTimeZone) ? browserTimeZone : 'UTC',
  defaultCountryCode: callingCodeFor(browserTimeZone),
})

// The address follows the name until somebody edits it
const slugEdited = ref(false)
watch(() => state.name, (name) => {
  if (!slugEdited.value) {
    state.slug = slugify(name)
  }
})

const form = useTemplateRef('form')
const limitReached = ref(false)

function validate(values: typeof state): FormError[] {
  const errors: FormError[] = []
  if (values.name.trim().length < 2) {
    errors.push({ name: 'name', message: 'Give it a name of at least 2 characters.' })
  }

  if (!isValidSlug(values.slug)) {
    errors.push({ name: 'slug', message: 'Use 3 to 63 lower case letters, digits and hyphens, starting and ending with a letter or digit.' })
  }

  if (!/^[0-9]{1,4}$/.test(values.defaultCountryCode)) {
    errors.push({ name: 'defaultCountryCode', message: 'The calling code is 1 to 4 digits, without a plus.' })
  }

  return errors
}

const { mutateAsync: create, isPending: creating } = usePostTenants()

async function submit() {
  limitReached.value = false
  try {
    const made = await create({ body: { name: state.name.trim(), slug: state.slug, timeZone: state.timeZone, defaultCountryCode: state.defaultCountryCode } })
    await queryClient.invalidateQueries({ queryKey: getMeQueryKey() })
    lastOrganization.value = made.slug
    await router.push(`/t/${made.slug}`)
  }
  catch (error) {
    const status = getErrorStatus(error)
    const codes = getErrorCodes(error)
    if (status === 409) {
      form.value?.setErrors([{ name: 'slug', message: 'That address is taken. Try another.' }])
    }
    else if (codes.includes('slug-reserved')) {
      form.value?.setErrors([{ name: 'slug', message: 'That address is reserved. Pick another.' }])
    }
    else if (codes.includes('tenant-limit')) {
      limitReached.value = true
    }
    else if (status === 429) {
      toast.warning('Too many requests', { description: 'Wait a moment before trying again.' })
    }
    else {
      toast.error('Couldn\'t create organization', { description: getErrorReasons(error)[0] ?? 'Try again in a moment.' })
    }
  }
}

const pasted = ref('')
const pastedToken = computed(() => tokenFromInvite(pasted.value))
async function join() {
  if (pastedToken.value) {
    await router.push(`/join/${pastedToken.value}`)
  }
}
</script>

<template>
  <div class="space-y-12">
    <section class="space-y-6">
      <div>
        <h1 class="type-display text-3xl">
          Create an organization
        </h1>
        <p class="mt-2 text-muted-foreground">
          Set up a workspace for your team. You'll start as an admin, and others can join with an invite link.
        </p>
      </div>

      <Alert
        v-if="limitReached"
        variant="warning"
      >
        <Icon name="lucide:triangle-alert" />
        <AlertTitle>Organization limit reached</AlertTitle>
        <AlertDescription>You've created the maximum number of organizations allowed. You can still join others with an invite link.</AlertDescription>
      </Alert>

      <AppForm
        ref="form"
        :state="state"
        :validate="validate"
        class="space-y-5 border-2 border-ink bg-card p-4 pb-6 sm:p-6 sm:pb-7"
        @submit="submit"
      >
        <AppField
          v-slot="{ control }"
          label="Name"
          name="name"
          required
        >
          <Input
            v-bind="control"
            v-model="state.name"
            placeholder="Acme Studio"
            autocomplete="organization"
          />
        </AppField>

        <AppField
          v-slot="{ control }"
          label="Address"
          name="slug"
          :description="`Your address will be /t/${state.slug || 'acme-studio'}`"
          required
        >
          <Input
            v-bind="control"
            v-model="state.slug"
            placeholder="acme-studio"
            autocapitalize="none"
            spellcheck="false"
            @update:model-value="slugEdited = true"
          />
        </AppField>

        <!-- The descriptions can take a different number of lines, and the controls line up under them all the same -->
        <div class="grid gap-5 sm:grid-cols-2 sm:*:justify-between">
          <AppField
            v-slot="{ control }"
            label="Time zone"
            name="timeZone"
            description="Bookings and schedules will use this time zone."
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
            description="Added to phone numbers entered without a country code."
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
                placeholder="65"
              />
            </div>
          </AppField>
        </div>

        <Button
          type="submit"
          size="lg"
          :loading="creating"
        >
          <Icon name="lucide:plus" />
          Make organization
        </Button>
      </AppForm>
    </section>

    <section class="space-y-4">
      <div>
        <h2 class="type-title text-xl">
          Join with an invite link
        </h2>
        <p class="mt-1 text-sm text-muted-foreground">
          Paste an invite link you received. An admin might need to approve you before you can start booking.
        </p>
      </div>

      <form
        class="flex gap-3 pe-1"
        @submit.prevent="join"
      >
        <Input
          v-model="pasted"
          class="flex-1"
          placeholder="https://.../join/..."
          aria-label="Link to join with"
        />
        <Button
          type="submit"
          variant="outline"
          :disabled="!pastedToken"
        >
          Join
        </Button>
      </form>
    </section>
  </div>
</template>
