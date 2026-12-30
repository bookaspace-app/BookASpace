<script setup lang="ts">
import { useGetAuthMe, usePostAuthLogin } from '~/api'
import type { FormError } from '~/lib/form'

definePageMeta({
  layout: 'landing',
})

const { data: me } = useGetAuthMe()
const form = useTemplateRef('form')
const showSignUpOnTelegramButton = ref(false)

const router = useRouter()
const { mutate: mutateLogin, isPending: isPendingLogin } = usePostAuthLogin()

const state = reactive({
  phone: '',
})

// Mask the input as 9999-9999, before anything else reads what was typed into it
function mask(event: Event) {
  const input = event.target as HTMLInputElement
  const digits = input.value.replace(/\D/g, '').slice(0, 8)
  const masked = digits.length > 4 ? `${digits.slice(0, 4)}-${digits.slice(4)}` : digits
  if (masked !== input.value) {
    input.value = masked
  }
}

function validate(values: typeof state): FormError[] {
  const errors: FormError[] = []
  const digits = values.phone.replace(/\D/g, '')

  if (!digits) {
    errors.push({ name: 'phone', message: 'Enter your phone number.' })
  }
  else if (digits.length !== 8) {
    errors.push({ name: 'phone', message: 'Enter an 8-digit Singapore phone number.' })
  }

  return errors
}

function submit() {
  const phone = `65${state.phone.replace('-', '')}`

  mutateLogin({
    body: { phone },
  }, {
    onError(error) {
      if (getErrorCodes(error).includes('EX02')) {
        showSignUpOnTelegramButton.value = true
      }

      // The API answers with a bare 401 when an OTP was requested less than a minute ago
      const message = getErrorReasons(error).join(' ') || (error.status === 401
        ? 'Wait a minute before you request another code.'
        : 'Something went wrong. Try again.')
      form.value?.setErrors([{ name: 'phone', message }])
    },
    async onSuccess() {
      await router.push({
        path: '/auth/verify',
        query: { phone },
      })
    },
  })
}
</script>

<template>
  <div class="flex flex-1 justify-center px-4 py-10 lg:py-20">
    <div class="w-full max-w-md">
      <Card class="gap-6 py-6 sm:py-8">
        <CardHeader class="gap-2.5 sm:px-8">
          <h1 class="type-display text-4xl">
            Log in
          </h1>
          <CardDescription>Enter your registered phone number. We send a code to your Telegram account.</CardDescription>
        </CardHeader>

        <CardContent class="sm:px-8">
          <AppForm
            ref="form"
            :state="state"
            :validate="validate"
            class="flex flex-col gap-5 pe-1 pb-1.5"
            @submit="submit"
          >
            <AppField
              v-slot="{ control }"
              label="Phone number"
              name="phone"
            >
              <PhoneInput
                v-bind="control"
                v-model="state.phone"
                autocomplete="tel-national"
                placeholder="8888-9999"
                class="h-14 text-xl font-semibold placeholder:font-normal md:text-xl"
                @input.capture="mask"
              />
            </AppField>

            <Button
              type="submit"
              size="lg"
              :loading="isPendingLogin"
            >
              Log in
            </Button>

            <Button
              v-if="showSignUpOnTelegramButton"
              as-child
              variant="outline"
              size="lg"
            >
              <a
                href="https://t.me/temasek_facility_booking_bot"
                target="_blank"
              >
                <Icon name="simple-icons:telegram" />
                Sign up on Telegram
              </a>
            </Button>
          </AppForm>
        </CardContent>
      </Card>

      <p
        v-if="me?.phone"
        class="mt-5 text-center text-sm"
      >
        You are already logged in as
        <NuxtLink
          to="/booking"
          class="font-semibold tabular-nums underline decoration-primary decoration-2 underline-offset-4 hover:decoration-4"
        >
          {{ me?.phone }}
        </NuxtLink>
      </p>
    </div>
  </div>
</template>
