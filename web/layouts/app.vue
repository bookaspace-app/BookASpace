<script setup lang="ts">
import { useGetAuthMe } from '~/api'

const { error } = useGetAuthMe()

const router = useRouter()

whenever(error, async () => {
  await router.push('/auth/login')
})
</script>

<template>
  <SidebarProvider>
    <AppSkipLink />
    <AppSidebar />

    <SidebarInset
      id="main"
      tabindex="-1"
      class="h-svh min-w-0 overflow-hidden"
    >
      <slot />
    </SidebarInset>
  </SidebarProvider>
</template>
