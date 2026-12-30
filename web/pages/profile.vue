<script setup lang="ts">
import { useGetAuthMe } from '~/api'

definePageMeta({
  layout: 'app',
})

const { data: me, isPending } = useGetAuthMe()

const fields = computed(() => [
  { label: 'Name', description: 'The name shown on your bookings', value: me.value?.name },
  { label: 'Phone', description: 'Your number, with its country code', value: me.value?.phone },
  { label: 'Telegram ID', description: 'The Telegram chat linked to your account', value: me.value?.telegramChatId },
  { label: 'Notification group', description: 'The Telegram group that receives your booking notifications', value: me.value?.notificationGroup },
])
</script>

<template>
  <AppPage title="Your profile">
    <dl class="bleed divide-y divide-border border-b border-border">
      <div
        v-for="field in fields"
        :key="field.label"
        class="grid gap-x-6 gap-y-2 px-(--gutter) py-3 sm:grid-cols-[20rem_minmax(0,1fr)] sm:items-center"
      >
        <dt>
          <span class="block font-semibold">{{ field.label }}</span>
          <span class="block text-sm text-muted-foreground">{{ field.description }}</span>
        </dt>
        <dd class="min-w-0 break-words tabular-nums">
          <Skeleton
            v-if="isPending"
            class="h-5 w-40"
          />
          <template v-else-if="field.value">
            {{ field.value }}
          </template>
          <span
            v-else
            class="text-muted-foreground"
          >Not set</span>
        </dd>
      </div>
    </dl>
  </AppPage>
</template>
