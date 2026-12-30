<script setup lang="ts">
import type { HTMLAttributes } from 'vue'
import { PanelLeft } from '@lucide/vue'
import { cn } from 'cn'
import { Button } from '~/components/ui/button'
import { useSidebar } from './utils'

const props = defineProps<{
  class?: HTMLAttributes['class']
}>()

const { toggleSidebar, isMobile, open, openMobile } = useSidebar()
</script>

<template>
  <Button
    data-sidebar="trigger"
    data-slot="sidebar-trigger"
    variant="ghost"
    size="icon"
    :aria-expanded="isMobile ? openMobile : open"
    :class="cn('size-9', props.class)"
    @click="toggleSidebar"
  >
    <PanelLeft />
    <span class="sr-only">Menu</span>
  </Button>
</template>
