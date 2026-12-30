<script setup lang="ts">
const route = useRoute()
const { org, isAdmin, path } = useTenant()

const booking = computed(() => [
  {
    label: 'Bookings',
    icon: 'lucide:calendar-days',
    to: path(),
    active: route.path === path() || route.path.startsWith(`${path('bookings')}/`),
  },
  { label: 'Timeline', icon: 'lucide:chart-gantt', to: path('timeline') },
  {
    label: 'New booking',
    icon: 'lucide:calendar-plus',
    to: path('book'),
    active: route.path === path('book') || route.path.startsWith(`${path('book')}/`),
  },
])

const managing = computed(() => [
  { label: 'People', icon: 'lucide:users-round', to: path('admin', 'members') },
  { label: 'Facilities', icon: 'lucide:building-2', to: path('admin', 'facilities') },
  { label: 'Teams', icon: 'lucide:layers', to: path('admin', 'teams') },
  { label: 'Invite links', icon: 'lucide:link', to: path('admin', 'invites') },
  { label: 'Settings', icon: 'lucide:settings', to: path('admin', 'settings') },
  { label: 'History', icon: 'lucide:history', to: path('admin', 'audit') },
])

const rest = computed(() => [
  { label: 'How to book', icon: 'lucide:book-open', to: path('guide') },
  { label: 'Switch organization', icon: 'lucide:arrow-left-right', to: '/orgs' },
  { label: 'Your account', icon: 'lucide:circle-user-round', to: '/account' },
])
</script>

<template>
  <Sidebar collapsible="icon">
    <SidebarHeader class="h-(--header-height) justify-center border-b-2 border-ink px-3 max-md:pe-12">
      <NuxtLink
        :to="path()"
        class="flex min-w-0 items-center gap-2.5"
      >
        <AppMark class="size-8 shrink-0" />
        <span class="type-title truncate group-data-[collapsible=icon]:hidden">
          {{ org?.name ?? 'Loading...' }}
        </span>
      </NuxtLink>
    </SidebarHeader>

    <SidebarContent
      as="nav"
      aria-label="Main"
    >
      <AppSidebarNav :links="booking" />
      <AppSidebarNav
        v-if="isAdmin"
        label="Manage"
        :links="managing"
      />
      <AppSidebarNav
        :links="rest"
        class="mt-auto"
      />
    </SidebarContent>

    <SidebarFooter class="flex-row items-center border-t-2 border-ink p-3 group-data-[collapsible=icon]:flex-col group-data-[collapsible=icon]:px-1">
      <div class="min-w-0 flex-1 group-data-[collapsible=icon]:hidden">
        <span class="block truncate text-sm font-semibold">{{ org?.me.displayName }}</span>
        <span class="block truncate text-xs text-muted-foreground">{{ isAdmin ? 'Admin' : 'Member' }}</span>
      </div>
      <AppColorMode />
      <AccountMenu />
    </SidebarFooter>
  </Sidebar>
</template>
