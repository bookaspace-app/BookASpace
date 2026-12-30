<script setup lang="ts">
import { useGetAuthMe } from '~/api'

// The old phone number sign in, until the switch to accounts
const accounts = usesAccounts()
const { data: me } = useGetAuthMe({ query: { enabled: !accounts } })
const { isLoaded, isSignedIn } = useAccountSession()
const signedIn = computed(() => accounts ? isLoaded.value && isSignedIn.value === true : !!me.value?.phone)
</script>

<template>
  <div class="flex min-h-svh flex-col">
    <header class="sticky top-0 z-40 border-b-2 border-ink bg-card">
      <div class="page-width flex h-(--header-height) items-center justify-between gap-1">
        <AppLogo />

        <div class="flex items-center gap-1 pe-1 sm:gap-2">
          <AppColorMode />

          <Button
            variant="outline"
            as-child
          >
            <NuxtLink
              v-if="signedIn"
              :to="accounts ? '/' : '/booking'"
            >Dashboard</NuxtLink>
            <NuxtLink
              v-else
              :to="accounts ? '/sign-in' : '/auth/login'"
            >{{ accounts ? 'Sign in' : 'Log in' }}</NuxtLink>
          </Button>
        </div>
      </div>
    </header>

    <main class="flex flex-1 flex-col">
      <div
        v-if="$growthbook.isOn('banner')"
        class="page-width pt-4"
      >
        <Alert variant="warning">
          <Icon name="lucide:triangle-alert" />
          <AlertTitle>{{ $growthbook.getFeatureValue('banner', 'This should not be here!') }}</AlertTitle>
        </Alert>
      </div>

      <div class="flex flex-1">
        <slot />
      </div>
    </main>
  </div>
</template>
