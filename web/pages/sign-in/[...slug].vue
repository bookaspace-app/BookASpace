<script setup lang="ts">
import { SignIn } from '@clerk/vue'
import { clerkAppearance } from '~/lib/clerk-appearance'

definePageMeta({
  layout: 'landing',
})

useHead({ title: 'Sign in' })

const mode = useAuthMode()
</script>

<template>
  <div class="flex flex-1 items-center justify-center p-4">
    <SignIn
      v-if="mode === 'clerk'"
      :appearance="clerkAppearance"
      routing="path"
      path="/sign-in"
      sign-up-url="/sign-up"
      fallback-redirect-url="/"
    />
    <Alert
      v-else
      class="max-w-md"
    >
      <Icon name="lucide:info" />
      <AlertTitle>Sign in isn't set up for this build</AlertTitle>
      <AlertDescription>This is a test build, where nobody needs to sign in.</AlertDescription>
    </Alert>
  </div>
</template>
