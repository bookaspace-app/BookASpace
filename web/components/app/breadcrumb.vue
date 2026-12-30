<script setup lang="ts">
import { Breadcrumb } from '~/components/ui/breadcrumb'

// The way back up from a page, as its title: the last is the page itself
defineProps<{ items: { label: string, to?: string }[] }>()
</script>

<template>
  <Breadcrumb class="min-w-0">
    <BreadcrumbList class="flex-nowrap">
      <template
        v-for="(item, index) in items"
        :key="index"
      >
        <BreadcrumbSeparator v-if="index" />
        <BreadcrumbItem
          class="min-w-0"
          :class="index < items.length - 1 && 'shrink-0'"
        >
          <BreadcrumbLink
            v-if="item.to && index < items.length - 1"
            as-child
          >
            <NuxtLink :to="item.to">{{ item.label }}</NuxtLink>
          </BreadcrumbLink>
          <h1
            v-else
            class="flex min-w-0"
          >
            <BreadcrumbPage class="type-title truncate text-lg">
              {{ item.label }}
            </BreadcrumbPage>
          </h1>
        </BreadcrumbItem>
      </template>
    </BreadcrumbList>
  </Breadcrumb>
</template>
