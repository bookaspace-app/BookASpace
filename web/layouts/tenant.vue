<script setup lang="ts">
const { org, error, isPending, slug } = useTenant()
const lastOrganization = useLocalStorage<string | null>('bookaspace:last-organization', null)

// Where they were last is where they go next time
watch(org, (value) => {
  if (value) {
    lastOrganization.value = slug.value
    useHead({ titleTemplate: `%s | ${value.name}` })
  }
})
</script>

<template>
  <SidebarProvider>
    <AppSkipLink />
    <TenantSidebar v-if="org" />

    <SidebarInset
      id="main"
      tabindex="-1"
      class="h-svh min-w-0 overflow-hidden"
    >
      <div
        v-if="isPending"
        class="flex flex-1 items-center justify-center"
      >
        <Spinner class="size-6" />
      </div>
      <TenantUnavailable
        v-else-if="error"
        :error="error"
      />
      <slot v-else />
    </SidebarInset>
  </SidebarProvider>
</template>
