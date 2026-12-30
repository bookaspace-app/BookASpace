<script setup lang="ts">
import { useGetMe } from '~/api'
import { useSidebar } from '~/components/ui/sidebar'

// Ordered by what is done: book, see what is booked, and, for admins, look after it. A part with more than one page has them as tabs
// (composables/tenant-pages.ts), so that there is one link to it here.
const route = useRoute()
const { org, slug, isAdmin, path } = useTenant()
const { setOpenMobile } = useSidebar()
const pages = useTenantPages()

const at = (tabs: { to: string }[]) => tabs.some(tab => tab.to === route.path)

const booking = computed(() => [
  {
    label: 'Bookings',
    icon: 'lucide:calendar-days',
    to: path(),
    active: at(pages.bookings.value) || route.path.startsWith(`${path('bookings')}/`),
  },
])

const managing = computed(() => [
  { label: 'Facilities', icon: 'lucide:building-2', to: path('admin', 'facilities') },
  { label: 'People', icon: 'lucide:users-round', to: path('admin', 'members'), active: at(pages.people.value) },
  { label: 'Settings', icon: 'lucide:settings', to: path('admin', 'settings'), active: at(pages.settings.value) },
])

const help = computed(() => [
  { label: 'How to book', icon: 'lucide:book-open', to: path('guide') },
])

const { data: me } = useGetMe()
const others = computed(() => (me.value?.memberships ?? []).filter(m => m.status === 'Active' && m.tenantSlug !== slug.value))
</script>

<template>
  <Sidebar collapsible="icon">
    <SidebarHeader class="h-(--header-height) justify-center border-b-2 border-ink p-0 max-md:pe-12">
      <!-- Where they are, and the way to somewhere else -->
      <DropdownMenu>
        <DropdownMenuTrigger
          class="flex h-full min-w-0 items-center gap-2.5 px-3 -outline-offset-2 hover:bg-sidebar-accent group-data-[collapsible=icon]:justify-center group-data-[collapsible=icon]:px-0"
          :aria-label="`${org?.name ?? 'Organization'}: switch organization`"
        >
          <AppMark class="size-8 shrink-0" />
          <span class="type-title min-w-0 flex-1 truncate text-start group-data-[collapsible=icon]:hidden">{{ org?.name ?? 'Loading...' }}</span>
          <Icon
            name="lucide:chevrons-up-down"
            class="size-4 shrink-0 group-data-[collapsible=icon]:hidden"
          />
        </DropdownMenuTrigger>
        <DropdownMenuContent
          align="start"
          class="ms-2 w-60"
          @click="setOpenMobile(false)"
        >
          <DropdownMenuItem
            v-for="place in others"
            :key="place.tenantSlug"
            as-child
          >
            <NuxtLink :to="`/t/${place.tenantSlug}`">
              <Icon name="lucide:arrow-left-right" />
              <span class="truncate">{{ place.tenantName }}</span>
            </NuxtLink>
          </DropdownMenuItem>
          <DropdownMenuSeparator v-if="others.length" />
          <DropdownMenuItem as-child>
            <NuxtLink to="/orgs">
              <Icon name="lucide:layout-list" />
              All your organizations
            </NuxtLink>
          </DropdownMenuItem>
          <DropdownMenuItem as-child>
            <NuxtLink to="/account">
              <Icon name="lucide:circle-user-round" />
              Your account
            </NuxtLink>
          </DropdownMenuItem>
        </DropdownMenuContent>
      </DropdownMenu>
    </SidebarHeader>

    <SidebarContent
      as="nav"
      aria-label="Main"
    >
      <AppSidebarBook
        :to="path('book')"
        :active="route.path.startsWith(path('book')) && !route.path.startsWith(path('bookings'))"
      />
      <AppSidebarNav :links="booking" />
      <AppSidebarNav
        v-if="isAdmin"
        label="Manage"
        :links="managing"
      />
      <AppSidebarNav
        :links="help"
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
