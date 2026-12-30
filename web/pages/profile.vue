<script setup lang="ts">
import { useGetAuthMe } from '~/api'

definePageMeta({
  layout: 'app',
})

const { data: me, isPending } = useGetAuthMe()

const fields = computed(() => [
  { label: 'Name', description: 'Your display name in the system', value: me.value?.name },
  { label: 'Phone', description: 'Phone number including country code', value: me.value?.phone },
  { label: 'Telegram ID', description: 'Your unique Telegram user or chat ID', value: me.value?.telegramChatId },
  { label: 'Notification group', description: 'Channel or group where booking notifications are sent', value: me.value?.notificationGroup },
])
</script>

<template>
  <AppPage title="Your profile">
    <Card class="mx-auto w-full max-w-3xl gap-0 pb-0">
      <CardHeader class="border-b-2 border-ink pb-5 [.border-b]:pb-5">
        <CardTitle>Profile</CardTitle>
        <CardDescription>Your profile information and linked notification settings.</CardDescription>
      </CardHeader>

      <dl class="divide-y divide-border">
        <div
          v-for="field in fields"
          :key="field.label"
          class="grid gap-x-6 gap-y-2 px-5 py-4 sm:grid-cols-2 sm:items-center"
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
    </Card>
  </AppPage>
</template>
