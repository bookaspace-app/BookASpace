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
    <AppSidebar />

    <SidebarInset class="h-svh min-w-0 overflow-hidden">
      <slot />
    </SidebarInset>
  </SidebarProvider>
</template>
