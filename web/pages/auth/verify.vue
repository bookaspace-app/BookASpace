<script setup lang="ts">
import { usePostAuthVerify } from '~/api'
import type { FormError } from '~/lib/form'

definePageMeta({
  layout: 'landing',
})

const router = useRouter()
const form = useTemplateRef('form')
const state = reactive({
  otp: [] as number[],
})
const otp = computed(() => state.otp.join(''))

const phone = useRoute().query.phone as string
const { mutate: mutateVerify, isPending: isPendingVerify } = usePostAuthVerify()

const displayPhone = computed(() => {
  const match = /^65(\d{4})(\d{4})$/.exec(phone ?? '')
  return match ? `+65 ${match[1]} ${match[2]}` : phone
})

function validate(): FormError[] {
  const errors: FormError[] = []

  if (otp.value.length !== 6) {
    errors.push({ name: 'otp', message: 'Please enter the 6-digit code.' })
  }

  return errors
}

function submit() {
  mutateVerify({ body: { code: otp.value, phone } }, {
    onError(error) {
      // The API rejects a wrong or expired OTP with a bare 401
      form.value?.setErrors([{ name: 'otp', message: getErrorReasons(error).join(' ') || 'The code is invalid or has expired.' }])
    },
    async onSuccess() {
      await router.push('/booking')
    },
  })
}

const slots = useTemplateRef('slots')
onMounted(() => slots.value?.[0]?.$el.focus())
</script>

<template>
  <div class="flex flex-1 justify-center px-4 py-10 lg:py-20">
    <Card class="h-fit w-full max-w-md gap-6 py-6 sm:py-8">
      <CardHeader class="gap-2.5 sm:px-8">
        <h1 class="type-display text-3xl sm:text-4xl">
          Enter verification code
        </h1>
        <CardDescription>
          Enter the 6-digit code sent to your Telegram account
        </CardDescription>
        <Badge
          v-if="displayPhone"
          variant="outline"
          class="text-sm"
        >
          <Icon name="lucide:smartphone" />
          {{ displayPhone }}
        </Badge>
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
            name="otp"
          >
            <PinInput
              v-model="state.otp"
              type="number"
              otp
            >
              <PinInputGroup class="w-full">
                <PinInputSlot
                  v-for="(_, index) in 6"
                  :key="index"
                  ref="slots"
                  :index="index"
                  :aria-invalid="control['aria-invalid']"
                  :aria-describedby="control['aria-describedby']"
                  class="h-14 min-w-0 flex-1 text-2xl"
                />
              </PinInputGroup>
            </PinInput>
          </AppField>

          <Button
            type="submit"
            size="lg"
            :loading="isPendingVerify"
          >
            Login
          </Button>

          <Button
            as-child
            variant="outline"
            size="lg"
          >
            <a href="tg://resolve?domain=temasek_facility_booking_bot">
              <Icon name="simple-icons:telegram" />
              Open Telegram
            </a>
          </Button>
        </AppForm>
      </CardContent>
    </Card>
  </div>
</template>
