<script setup lang="ts">
import { useSidebar } from '~/components/ui/sidebar'

export interface NavigationLink {
  label: string
  /** Such as `lucide:calendar-days` */
  icon: string
  to: string
  /** Opened in a tab of its own */
  external?: boolean
  /** Whether it is where they are, when that is more than being at `to` exactly */
  active?: boolean
}

// A group of links in the sidebar of the app. On a phone the sidebar is over the page, and goes once one is picked.
defineProps<{
  label?: string
  links: NavigationLink[]
}>()

const route = useRoute()
const { setOpenMobile } = useSidebar()
const isActive = (link: NavigationLink) => link.active ?? route.path === link.to
</script>

<template>
  <SidebarGroup>
    <SidebarGroupLabel v-if="label">
      {{ label }}
    </SidebarGroupLabel>
    <SidebarMenu>
      <SidebarMenuItem
        v-for="link in links"
        :key="link.to"
      >
        <SidebarMenuButton
          as-child
          :is-active="isActive(link)"
          :tooltip="link.label"
        >
          <NuxtLink
            :to="link.to"
            :target="link.external ? '_blank' : undefined"
            :aria-current="isActive(link) ? 'page' : undefined"
            @click="setOpenMobile(false)"
          >
            <Icon :name="link.icon" />
            <span class="group-data-[collapsible=icon]:sr-only">{{ link.label }}</span>
          </NuxtLink>
        </SidebarMenuButton>
      </SidebarMenuItem>
    </SidebarMenu>
  </SidebarGroup>
</template>
