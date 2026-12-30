<script setup lang="ts">
import { useGetAuthMe } from '~/api'
import { useSidebar } from '~/components/ui/sidebar'

const route = useRoute()
const { setOpenMobile } = useSidebar()
const { data: me } = useGetAuthMe()

const links = computed(() => [
  {
    label: 'Bookings',
    icon: 'lucide:calendar-days',
    to: '/booking',
    active: route.path === '/booking' || (route.path.startsWith('/booking/') && !route.path.startsWith('/booking/new') && !route.path.startsWith('/booking/timeline')),
  },
  { label: 'Timeline', icon: 'lucide:chart-gantt', to: '/booking/timeline' },
  { label: 'New booking', icon: 'lucide:calendar-plus', to: '/booking/new', active: route.path.startsWith('/booking/new') },
  { label: 'My profile', icon: 'lucide:circle-user-round', to: '/profile' },
  { label: `What's new`, icon: 'lucide:sparkles', to: '/changelog' },
])

const help = [
  { label: 'FAQs', icon: 'lucide:circle-help', to: '/faqs' },
  { label: 'Contact us', icon: 'lucide:send', to: 'https://t.me/shadypastures', external: true },
]
</script>

<template>
  <Sidebar collapsible="icon">
    <SidebarHeader class="h-(--header-height) justify-center border-b-2 border-ink px-3 max-md:pe-12">
      <NuxtLink
        to="/booking"
        class="flex min-w-0 items-center gap-2.5"
      >
        <AppMark class="size-8 shrink-0" />
        <span class="type-title truncate group-data-[collapsible=icon]:hidden">Book A Space</span>
        <Badge
          variant="outline"
          class="group-data-[collapsible=icon]:hidden"
        >
          Beta
        </Badge>
      </NuxtLink>
    </SidebarHeader>

    <SidebarContent
      as="nav"
      aria-label="Main"
    >
      <AppSidebarNav :links="links" />
      <AppSidebarNav
        label="Help"
        :links="help"
        class="mt-auto"
      />
    </SidebarContent>

    <SidebarFooter class="flex-row items-center border-t-2 border-ink p-3 group-data-[collapsible=icon]:flex-col group-data-[collapsible=icon]:px-1">
      <NuxtLink
        to="/profile"
        aria-label="My profile"
        class="flex min-w-0 flex-1 items-center gap-2.5 p-1 hover:bg-sidebar-accent"
        @click="setOpenMobile(false)"
      >
        <Avatar>
          <AvatarFallback><Icon name="lucide:user-round" /></AvatarFallback>
        </Avatar>
        <span class="min-w-0 group-data-[collapsible=icon]:hidden">
          <span class="block truncate text-sm font-semibold">{{ me?.name ?? 'Loading...' }}</span>
          <span class="block truncate text-xs text-muted-foreground">{{ me?.phone }}</span>
        </span>
      </NuxtLink>
      <AppColorMode />
    </SidebarFooter>
  </Sidebar>
</template>
