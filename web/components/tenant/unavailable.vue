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
    toast.error('Couldn\'t restore organization', { description: getErrorReasons(e)[0] ?? 'Try again in a moment.' })
  }
}

const shown = computed(() => {
  switch (code.value) {
    case 'pending':
      return { icon: 'lucide:hourglass', title: 'Waiting for an admin', description: 'An admin needs to approve your access before you can view this organization.' }
    case 'pending-deletion':
      return {
        icon: 'lucide:trash-2',
        title: 'This organization is to be deleted',
        description: `An admin scheduled this organization for deletion${deletedOn.value ? `, on ${deletedOn.value} at the earliest` : ''}. Access is suspended${canRestore.value ? ', but you can restore it' : ', and any admin can restore it'}.`,
      }
    case 'unavailable':
      return { icon: 'lucide:circle-slash', title: 'This organization isn\'t available', description: 'It has been temporarily suspended. Check with an administrator.' }
    default:
      return status.value === 404
        ? { icon: 'lucide:circle-slash', title: 'There is no such organization', description: 'This organization doesn\'t exist, or you might not be a member.' }
        : { icon: 'lucide:circle-slash', title: 'Something went wrong', description: 'Please try again in a moment.' }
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
        Restore it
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
