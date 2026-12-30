<script setup lang="ts">
import { UserButton } from '@clerk/vue'
import { clerkAppearance } from '~/lib/clerk-appearance'

const mode = useAuthMode()
</script>

<template>
  <UserButton
    v-if="mode === 'clerk'"
    :appearance="clerkAppearance"
    after-sign-out-url="/"
  />
  <Avatar v-else>
    <AvatarFallback><Icon name="lucide:user-round" /></AvatarFallback>
  </Avatar>
</template>
