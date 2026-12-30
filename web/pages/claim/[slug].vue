<script setup lang="ts">
import { toast } from 'vue-sonner'
import { useGetClaimsBySlug, useGetMe, usePostClaimsBySlugStart } from '~/api'

definePageMeta({
  layout: 'account',
})

useHead({ title: 'Take over your place' })

const route = useRoute()
const router = useRouter()
const lastOrganization = useLocalStorage<string | null>('bookaspace:last-organization', null)

const slug = computed(() => String(route.params.slug))
const { data: claim, isPending, error } = useGetClaimsBySlug({ path: computed(() => ({ slug: slug.value })) }, { query: { retry: false } })

const link = ref<{ url: string, expiresAt: Date } | undefined>()
const { mutateAsync: start, isPending: starting } = usePostClaimsBySlugStart()

async function makeLink() {
  try {
    const started = await start({ path: { slug: slug.value } })
    link.value = { url: started.url, expiresAt: started.expiresAt }
  }
  catch {
    toast.error('Unable to generate link', { description: 'Please try again in a moment.' })
  }
}

// Once the link has been opened in Telegram, the place is theirs, and the app can go in
const waiting = computed(() => link.value !== undefined)
const { data: me } = useGetMe({ query: { refetchInterval: computed(() => waiting.value ? 3000 : false) } })
watch(me, async (value) => {
  if (waiting.value && value?.memberships.some(m => m.tenantSlug === slug.value && m.status === 'Active')) {
    lastOrganization.value = slug.value
    await router.push(`/t/${slug.value}`)
  }
})
</script>

<template>
  <Skeleton
    v-if="isPending"
    class="h-24 w-full"
  />

  <AppNotice
    v-else-if="error || !claim"
    icon="lucide:circle-slash"
    title="There is nothing to take over here"
    description="This organization is no longer accepting claims, or you are already an active member."
  >
    <Button
      as-child
      variant="outline"
    >
      <NuxtLink to="/">Back to organizations</NuxtLink>
    </Button>
  </AppNotice>

  <div
    v-else
    class="space-y-6"
  >
    <div>
      <h1 class="type-display text-3xl wrap-break-word">
        Take over your place in {{ claim.organizationName }}
      </h1>
      <p class="mt-2 text-muted-foreground">
        Your previous account was linked to your phone number. Open the link from the same Telegram account you used previously.
      </p>
    </div>

    <Button
      v-if="!link"
      size="lg"
      :loading="starting"
      @click="makeLink"
    >
      <Icon name="lucide:link" />
      Get my link
    </Button>

    <div
      v-else
      class="space-y-5 border-2 border-ink bg-card p-4 sm:p-6"
    >
      <Button
        as-child
        size="lg"
      >
        <NuxtLink
          :to="link.url"
          target="_blank"
        >
          <Icon name="simple-icons:telegram" />
          Open in Telegram
        </NuxtLink>
      </Button>
      <div class="space-y-3 text-sm">
        <p class="flex items-start gap-2 font-semibold">
          <Spinner class="mt-0.5 shrink-0" />
          The link is valid for 10 minutes and can only be used once. Once verified in Telegram, you will be redirected automatically.
        </p>
        <p class="text-muted-foreground">
          If Telegram reports that your chat is not linked to any account, ensure you are signed in with the same Telegram account as before.
        </p>
      </div>
    </div>
  </div>
</template>
