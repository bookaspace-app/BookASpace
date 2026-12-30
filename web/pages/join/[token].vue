<script setup lang="ts">
import { useQueryClient } from '@tanstack/vue-query'
import { toast } from 'vue-sonner'
import { getMeQueryKey, useGetInvitesByToken, useGetMe, usePostInvitesByTokenAccept } from '~/api'

definePageMeta({
  layout: 'account',
})

useHead({ title: 'Join' })

const route = useRoute()
const router = useRouter()
const queryClient = useQueryClient()
const lastOrganization = useLocalStorage<string | null>('bookaspace:last-organization', null)

const token = computed(() => String(route.params.token))
const { data: invite, isPending, error } = useGetInvitesByToken({ path: computed(() => ({ token: token.value })) }, { query: { retry: false } })
const { data: me } = useGetMe()

const displayName = ref('')
watch(me, (value) => {
  if (value && !displayName.value) {
    displayName.value = value.name ?? ''
  }
}, { immediate: true })

const outcome = ref<{ slug: string, status: string, name: string } | undefined>()
const removed = ref(false)
const full = ref(false)
const { mutateAsync: accept, isPending: joining } = usePostInvitesByTokenAccept()

async function join() {
  try {
    const joined = await accept({ path: { token: token.value }, body: { displayName: displayName.value.trim() || undefined } })
    await queryClient.invalidateQueries({ queryKey: getMeQueryKey() })
    if (joined.status === 'Active') {
      lastOrganization.value = joined.slug
      await router.push(`/t/${joined.slug}`)
    }
    else {
      outcome.value = { slug: joined.slug, status: joined.status, name: joined.organizationName }
    }
  }
  catch (e) {
    if (getErrorCodes(e).includes('removed')) {
      removed.value = true
    }
    else if (getErrorCodes(e).includes('member-limit')) {
      full.value = true
    }
    else if (getErrorStatus(e) === 404) {
      await queryClient.invalidateQueries({ queryKey: [{ url: '/invites/:token' }] })
    }
    else {
      toast.error('Couldn\'t join', { description: 'Try again in a moment.' })
    }
  }
}
</script>

<template>
  <div class="space-y-6">
    <Alert
      v-if="full"
      variant="warning"
    >
      <Icon name="lucide:users-round" />
      <AlertTitle>This organization is full</AlertTitle>
      <AlertDescription>It has reached its member limit. An admin must remove a member before anyone else can join.</AlertDescription>
    </Alert>

    <AppNotice
      v-if="outcome"
      icon="lucide:hourglass"
      :title="`You asked to join ${outcome.name}`"
      description="You can book once an admin approves your request. You can leave this page while you wait."
    >
      <Button
        as-child
        variant="outline"
      >
        <NuxtLink to="/orgs">Back to organizations</NuxtLink>
      </Button>
    </AppNotice>

    <AppNotice
      v-else-if="removed"
      icon="lucide:triangle-alert"
      title="You were removed from this organization"
      description="Ask an admin to restore your access."
    />

    <Skeleton
      v-else-if="isPending"
      class="h-24 w-full"
    />

    <AppNotice
      v-else-if="error || !invite"
      icon="lucide:link-2-off"
      title="This link doesn't work"
      description="It has expired, been revoked or reached its limit. Ask an admin for a new one."
    >
      <Button
        as-child
        variant="outline"
      >
        <NuxtLink to="/onboarding">Create an organization instead</NuxtLink>
      </Button>
    </AppNotice>

    <template v-else>
      <div>
        <h1 class="type-display text-3xl wrap-break-word">
          Join {{ invite.organizationName }}
        </h1>
        <p class="mt-2 text-muted-foreground">
          {{ invite.requiresApproval ? 'An admin must approve you before you can book.' : 'You can book as soon as you join.' }}
        </p>
      </div>

      <form
        class="space-y-5 border-2 border-ink bg-card p-4 pb-6 sm:p-6 sm:pb-7"
        @submit.prevent="join"
      >
        <AppField
          v-slot="{ control }"
          label="Your name"
          description="Other members see this name."
        >
          <Input
            v-bind="control"
            v-model="displayName"
            autocomplete="name"
          />
        </AppField>

        <Button
          type="submit"
          size="lg"
          :loading="joining"
        >
          <Icon name="lucide:user-plus" />
          {{ invite.requiresApproval ? 'Ask to join' : 'Join' }}
        </Button>
      </form>
    </template>
  </div>
</template>
