<script setup lang="ts">
import { useQueryClient } from '@tanstack/vue-query'
import { toast } from 'vue-sonner'
import { getMeQueryKey, getOrgQueryKey, useDeleteTenantsDeletion, useGetMe } from '~/api'

const props = defineProps<{
  error: unknown
}>()

const queryClient = useQueryClient()
// From the address, not from useTenant(): that asks for the organization again each time it is mounted, and this is shown because it can't be had
const slug = computed(() => String(useRoute().params.slug))

// What went wrong decides what is said: an organization that isn't there, or that they aren't in, look the same on purpose
const status = computed(() => getErrorStatus(props.error))
const code = computed(() => (getProblemDetails(props.error) as { code?: string } | undefined)?.code)

// One that is to be deleted says when, and an admin of it can take that back, until it has been
const { data: me } = useGetMe()
const place = computed(() => me.value?.memberships.find(m => m.tenantSlug === slug.value))
const deletedOn = computed(() => (place.value?.deleteAfter ? new Intl.DateTimeFormat('en-SG', { dateStyle: 'medium' }).format(place.value.deleteAfter) : undefined))
const canRestore = computed(() => code.value === 'pending-deletion' && place.value?.role === 'Admin')

const { mutateAsync: restore, isPending: restoring } = useDeleteTenantsDeletion()
async function restoreIt() {
  try {
    await restore({ path: { slug: slug.value }, body: undefined })
    await queryClient.invalidateQueries({ queryKey: getMeQueryKey() })
    await queryClient.invalidateQueries({ queryKey: getOrgQueryKey({ path: { slug: slug.value } }) })
    toast.success('Organization restored')
  }
  catch (e) {
    toast.error('Couldn\'t restore the organization', { description: getErrorReasons(e)[0] ?? 'Try again in a moment.' })
  }
}

const shown = computed(() => {
  switch (code.value) {
    case 'pending':
      return { icon: 'lucide:hourglass', title: 'Waiting for approval', description: 'You can open this organization once an admin approves you.' }
    case 'pending-deletion':
      return {
        icon: 'lucide:trash-2',
        title: 'This organization is scheduled for deletion',
        description: `It will be deleted${deletedOn.value ? ` on or after ${deletedOn.value}` : ' soon'}, and nobody can use it until then. ${canRestore.value ? 'You can still restore it.' : 'An admin can still restore it.'}`,
      }
    case 'unavailable':
      return { icon: 'lucide:circle-slash', title: 'This organization isn\'t available', description: 'It has been suspended. Ask an admin for details.' }
    default:
      return status.value === 404
        ? { icon: 'lucide:circle-slash', title: 'Organization not found', description: 'It doesn\'t exist, or you are not a member.' }
        : { icon: 'lucide:circle-slash', title: 'Something went wrong', description: 'Try again in a moment.' }
  }
})
</script>

<template>
  <div class="flex flex-1 items-center justify-center p-4 sm:p-6">
    <AppNotice v-bind="shown">
      <Button
        v-if="canRestore"
        :loading="restoring"
        @click="restoreIt"
      >
        <Icon name="lucide:undo-2" />
        Restore organization
      </Button>
      <Button
        as-child
        variant="outline"
      >
        <NuxtLink to="/orgs">Your organizations</NuxtLink>
      </Button>
    </AppNotice>
  </div>
</template>
