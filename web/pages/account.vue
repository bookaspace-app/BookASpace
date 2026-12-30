<script setup lang="ts">
import { useQueryClient } from '@tanstack/vue-query'
import { toast } from 'vue-sonner'
import { getMeExport, getMeTelegramQueryKey, useDeleteMeTelegram, useGetMe, useGetMeTelegram, usePostMeTelegramLink } from '~/api'

definePageMeta({
  layout: 'account',
})

useHead({ title: 'Your account' })

const queryClient = useQueryClient()
const { data: me } = useGetMe()
const { canManageAccount, manageAccount } = useAccountSession()

const connecting = ref(false)
// Shown as well as opened, as browsers can block a window that is opened after waiting for the link
const linkUrl = ref<string>()
const { data: telegram } = useGetMeTelegram({ query: { refetchInterval: computed(() => connecting.value ? 3000 : false) } })
watch(() => telegram.value?.linked, (linked) => {
  if (linked && connecting.value) {
    connecting.value = false
    linkUrl.value = undefined
    toast.success('Telegram is connected')
  }
})

const { mutateAsync: makeLink, isPending: makingLink } = usePostMeTelegramLink()
async function connect() {
  try {
    const link = await makeLink(undefined)
    connecting.value = true
    linkUrl.value = link.url
    window.open(link.url, '_blank', 'noopener')
  }
  catch (error) {
    toast.error(getErrorStatus(error) === 429 ? 'Too many attempts' : 'Couldn\'t create link', { description: 'Try again in a moment.' })
  }
}

const { mutateAsync: disconnectTelegram, isPending: disconnecting } = useDeleteMeTelegram()
async function disconnect() {
  await disconnectTelegram(undefined)
  connecting.value = false
  linkUrl.value = undefined
  await queryClient.invalidateQueries({ queryKey: getMeTelegramQueryKey() })
}

// A copy of what is kept about them, which is theirs to have
const downloading = ref(false)
async function downloadMyData() {
  downloading.value = true
  try {
    downloadJson('my-data.json', await getMeExport().unwrap())
  }
  catch (error) {
    toast.error(getErrorStatus(error) === 429 ? 'Too many attempts' : 'Couldn\'t export data', { description: 'Try again in a moment.' })
  }
  finally {
    downloading.value = false
  }
}

const fields = computed(() => [
  { label: 'Name', description: 'Used everywhere unless changed for a specific organization.', value: me.value?.name },
  { label: 'Email', description: 'The email you sign in with', value: me.value?.email },
])
</script>

<template>
  <div class="space-y-8">
    <div>
      <h1 class="type-display text-3xl">
        Your account
      </h1>
      <p class="mt-2 text-muted-foreground">
        Manage your account details, notifications, and personal data.
      </p>
    </div>

    <div class="divide-y divide-border border-2 border-ink bg-card">
      <dl class="divide-y divide-border">
        <div
          v-for="field in fields"
          :key="field.label"
          class="flex flex-wrap items-center justify-between gap-x-8 gap-y-2 p-4"
        >
          <dt class="text-sm">
            <span class="font-semibold">{{ field.label }}</span>
            <span class="block text-muted-foreground">{{ field.description }}</span>
          </dt>
          <dd class="min-w-0 font-semibold wrap-anywhere">
            {{ field.value ?? 'None' }}
          </dd>
        </div>
      </dl>

      <div
        v-if="canManageAccount"
        class="p-4 pb-5"
      >
        <Button
          variant="outline"
          @click="manageAccount"
        >
          <Icon name="lucide:user-pen" />
          Change name or email
        </Button>
      </div>
    </div>

    <AccountNames :me="me" />

    <section class="space-y-2">
      <div class="flex items-center gap-2.5">
        <h2 class="type-title text-lg">
          Telegram
        </h2>
        <Badge
          v-if="telegram?.linked"
          variant="success"
        >
          Connected
        </Badge>
      </div>

      <div class="space-y-4 border-2 border-ink bg-card p-4 pb-5">
        <p class="text-sm text-muted-foreground">
          Receive booking updates across all your organizations on Telegram.
        </p>

        <div class="flex flex-wrap gap-3">
          <template v-if="telegram?.linked">
            <Button
              variant="outline"
              :loading="makingLink"
              @click="connect"
            >
              Connect another chat
            </Button>
            <Button
              variant="ghost"
              class="text-destructive"
              :loading="disconnecting"
              @click="disconnect"
            >
              Disconnect
            </Button>
          </template>
          <Button
            v-else
            :loading="makingLink"
            @click="connect"
          >
            <Icon name="simple-icons:telegram" />
            Connect Telegram
          </Button>
        </div>

        <p
          v-if="connecting && !telegram?.linked"
          class="flex items-start gap-2 text-sm"
        >
          <Spinner class="mt-0.5 shrink-0" />
          Press Start in Telegram to connect your account. This page will update automatically.
        </p>

        <Button
          v-if="linkUrl"
          as-child
          variant="link"
        >
          <NuxtLink
            :to="linkUrl"
            target="_blank"
          >Telegram didn't open? Open the bot</NuxtLink>
        </Button>
      </div>
    </section>

    <section class="space-y-2">
      <h2 class="type-title text-lg">
        Your data
      </h2>
      <div class="flex flex-wrap items-center justify-between gap-x-8 gap-y-4 border-2 border-ink bg-card p-4 pe-5 pb-5">
        <p class="max-w-xs text-sm text-muted-foreground">
          Download your profile, memberships, and booking history as a JSON file.
        </p>
        <Button
          variant="outline"
          :loading="downloading"
          @click="downloadMyData"
        >
          <Icon name="lucide:download" />
          Download my data
        </Button>
      </div>
    </section>
  </div>
</template>
