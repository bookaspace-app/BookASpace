<script setup lang="ts">
// The pages for admins. What they change can't be changed by anybody else, and the API says so, but there is no point in showing a
// member a page of errors: and the links to them are not shown to a member either.
const { isAdmin, path } = useTenant()
</script>

<template>
  <slot v-if="isAdmin" />
  <div
    v-else
    class="flex flex-1 items-center justify-center p-4 sm:p-6"
  >
    <AppNotice
      icon="lucide:shield-alert"
      title="Only admins can do this"
      description="You need administrator privileges to view or make changes to this page."
    >
      <Button
        as-child
        variant="outline"
      >
        <NuxtLink :to="path()">Back to bookings</NuxtLink>
      </Button>
    </AppNotice>
  </div>
</template>
