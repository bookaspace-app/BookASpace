<script setup lang="ts">
import { SignUp } from '@clerk/vue'
import { clerkAppearance } from '~/lib/clerk-appearance'

definePageMeta({
  layout: 'landing',
})

useHead({ title: 'Create an account' })

const mode = useAuthMode()
</script>

<template>
  <div class="flex flex-1 items-center justify-center p-4">
    <SignUp
      v-if="mode === 'clerk'"
      :appearance="clerkAppearance"
      routing="path"
      path="/sign-up"
      sign-in-url="/sign-in"
      fallback-redirect-url="/"
    />
    <Alert
      v-else
      class="max-w-md"
    >
      <Icon name="lucide:info" />
      <AlertTitle>Sign up isn't set up for this build</AlertTitle>
      <AlertDescription>This is a test build, where nobody needs to sign in.</AlertDescription>
    </Alert>
  </div>
</template>
