<script setup lang="ts">
import type { FormError } from '~/lib/form'
import { useQueryClient } from '@tanstack/vue-query'
import { toast } from 'vue-sonner'
import { useDeleteOrgInvitesById, useGetOrgInvites, useGetOrgSettings, useGetOrgTeams, usePostOrgInvites, type OrgInvitesInviteResponse } from '~/api'

definePageMeta({
  layout: 'tenant',
})

useHead({ title: 'Invite links' })

type Invite = OrgInvitesInviteResponse
type Role = Invite['role']

const queryClient = useQueryClient()
const origin = useRequestURL().origin
const { slug, isAdmin } = useTenant()
const pages = useTenantPages()
const { df } = useTenantFormatter()
const path = computed(() => ({ slug: slug.value }))

const { data: invites, isPending, error } = useGetOrgInvites({ path }, { query: { enabled: isAdmin } })
const { data: teams } = useGetOrgTeams({ path }, { query: { enabled: isAdmin } })
const { data: settings } = useGetOrgSettings({ path }, { query: { enabled: isAdmin } })

const teamName = (id?: string | null) => (id ? teams.value?.find(u => u.id === id)?.name : undefined)
const NO_TEAM = 'none'
const teamItems = computed(() => [{ label: 'No team', value: NO_TEAM }, ...[...(teams.value ?? [])].sort((a, b) => a.name.localeCompare(b.name)).map(u => ({ label: u.name, value: u.id }))])
const roleItems: Array<{ label: string, value: Role }> = [{ label: 'Member', value: 'Member' }, { label: 'Admin', value: 'Admin' }]

const refresh = () => invalidateUnder(queryClient, slug.value, 'invites')

const statusLabel = { Active: 'Works', Expired: 'Ran out of time', Revoked: 'Stopped', UsedUp: 'Used up' } as const
const statusVariant = { Active: 'success', Expired: 'outline', Revoked: 'outline', UsedUp: 'outline' } as const

// Making one
const form = useTemplateRef('form')
const state = reactive({ role: 'Member' as Role, team: NO_TEAM, expiresInDays: 7, maxUses: 10 })
const problem = ref<string>()
// It is only ever shown here, so all of it is brought into view, with the link picked out to be copied
const madeAlert = useTemplateRef('madeAlert')
const madeLink = useTemplateRef('madeLink')
const made = ref<{ link: string, role: Role, team?: string, expiresAt: Date, maxUses: number }>()
const { mutateAsync: create, isPending: creating } = usePostOrgInvites()
const { copy, copied, isSupported } = useClipboard({ copiedDuring: 2000 })

function validate(values: typeof state): FormError[] {
  const errors: FormError[] = []
  if (!Number.isInteger(values.expiresInDays) || values.expiresInDays < 1 || values.expiresInDays > 30) {
    errors.push({ name: 'expiresInDays', message: 'It can work for 1 to 30 days.' })
  }

  if (!Number.isInteger(values.maxUses) || values.maxUses < 1 || values.maxUses > 100) {
    errors.push({ name: 'maxUses', message: 'Between 1 and 100 people can join with it.' })
  }

  return errors
}

async function submit() {
  problem.value = undefined
  try {
    const invite = await create({
      path: path.value,
      body: { role: state.role, teamId: state.team === NO_TEAM ? null : state.team, expiresInDays: state.expiresInDays, maxUses: state.maxUses },
    })
    made.value = { link: `${origin}/join/${invite.token}`, role: invite.role, team: teamName(invite.teamId), expiresAt: invite.expiresAt, maxUses: invite.maxUses }
    await refresh()
    madeLink.value?.$el.focus({ preventScroll: true })
    madeAlert.value?.$el.scrollIntoView({ block: 'nearest' })
  }
  catch (e) {
    const fields = getFieldErrors(e).filter(f => ['role', 'teamId', 'expiresInDays', 'maxUses'].includes(String(f.name)))
    if (fields.length) {
      form.value?.setErrors(fields)
    }
    else {
      // Such as there being as many links as there can be
      problem.value = getErrorReasons(e)[0] ?? 'Couldn\'t make the link. Try again.'
    }
  }
}

async function copyLink() {
  if (made.value) {
    await copy(made.value.link)
  }
}

// Stopping one from working, which is not undone
const { mutateAsync: revoke, isPending: revoking } = useDeleteOrgInvitesById()
const stopping = ref<Invite>()
const stoppingOpen = computed({
  get: () => !!stopping.value,
  set: (open: boolean) => {
    if (!open) {
      stopping.value = undefined
    }
  },
})
function askStop(invite: Invite) {
  stopping.value = invite
}

async function confirmStop() {
  if (!stopping.value) {
    return
  }

  try {
    await revoke({ path: { ...path.value, id: stopping.value.id }, body: undefined })
    toast.success('The link no longer works')
    stopping.value = undefined
    await refresh()
  }
  catch (e) {
    toast.error('Couldn\'t stop it', { description: getErrorReasons(e)[0] ?? 'Try again.' })
  }
}
</script>

<template>
  <TenantAdminGate>
    <AppPage :tabs="pages.people.value">
      <div class="grid max-w-3xl items-start gap-x-6 gap-y-4 xl:max-w-none xl:grid-cols-[26rem_minmax(0,1fr)]">
        <p class="text-sm text-muted-foreground xl:col-span-2">
          <template v-if="settings?.requireApproval">
            Send the link to whoever should join. Making an account when they open it is fine, and with approval on they wait until you let them in.
          </template>
          <template v-else>
            Send the link to whoever should join. They can make an account when they arrive, and opening the link adds them.
          </template>
        </p>

        <Card class="xl:row-span-2">
          <CardHeader>
            <h2 class="type-title text-lg">
              Make a link
            </h2>
          </CardHeader>
          <CardContent>
            <AppForm
              ref="form"
              :state="state"
              :validate="validate"
              class="space-y-5"
              @submit="submit"
            >
              <Alert
                v-if="problem"
                variant="destructive"
              >
                <Icon name="lucide:circle-alert" />
                <AlertDescription>{{ problem }}</AlertDescription>
              </Alert>

              <div class="grid gap-5 sm:grid-cols-2">
                <AppField
                  v-slot="{ control }"
                  label="They join as"
                  name="role"
                >
                  <Select v-model="state.role">
                    <SelectTrigger v-bind="control">
                      <SelectValue />
                    </SelectTrigger>
                    <SelectContent>
                      <SelectItem
                        v-for="item in roleItems"
                        :key="item.value"
                        :value="item.value"
                      >
                        {{ item.label }}
                      </SelectItem>
                    </SelectContent>
                  </Select>
                </AppField>

                <AppField
                  v-slot="{ control }"
                  label="In the team"
                  name="teamId"
                >
                  <Select v-model="state.team">
                    <SelectTrigger v-bind="control">
                      <SelectValue />
                    </SelectTrigger>
                    <SelectContent>
                      <SelectItem
                        v-for="item in teamItems"
                        :key="item.value"
                        :value="item.value"
                      >
                        {{ item.label }}
                      </SelectItem>
                    </SelectContent>
                  </Select>
                </AppField>

                <AppField
                  v-slot="{ control }"
                  label="Works for (days)"
                  name="expiresInDays"
                >
                  <Input
                    v-bind="control"
                    v-model.number="state.expiresInDays"
                    type="number"
                    min="1"
                    max="30"
                    class="tabular-nums"
                  />
                </AppField>

                <AppField
                  v-slot="{ control }"
                  label="People who can join"
                  name="maxUses"
                >
                  <Input
                    v-bind="control"
                    v-model.number="state.maxUses"
                    type="number"
                    min="1"
                    max="100"
                    class="tabular-nums"
                  />
                </AppField>
              </div>

              <!-- The orange goes to copying the link once there is one -->
              <Button
                type="submit"
                :variant="made ? 'outline' : 'default'"
                :loading="creating"
              >
                <Icon name="lucide:link" />
                Make link
              </Button>
            </AppForm>
          </CardContent>
        </Card>

        <Alert
          v-if="made"
          ref="madeAlert"
          variant="success"
          class="scroll-my-6 gap-3 border-4 pe-5 pb-5"
          data-testid="new-link"
        >
          <Icon name="lucide:check" />
          <AlertTitle class="type-title text-xl">
            Copy this link
          </AlertTitle>
          <AlertDescription class="w-full space-y-4">
            <p>
              Copy this link now. It won't be shown again, so if you lose it, you'll need to create a new one.
            </p>
            <div class="flex flex-wrap gap-3">
              <Input
                ref="madeLink"
                :model-value="made.link"
                class="min-w-48 flex-1 font-semibold"
                readonly
                aria-label="The link"
                @focus="($event.target as HTMLInputElement).select()"
              />
              <Button
                v-if="isSupported"
                class="min-w-28"
                @click="copyLink"
              >
                <Icon :name="copied ? 'lucide:check' : 'lucide:copy'" />
                {{ copied ? 'Copied' : 'Copy' }}
              </Button>
            </div>
            <p>
              Joins as {{ made.role.toLowerCase() }}{{ made.team ? `, in ${made.team}` : '' }}. Works until {{ df.format(made.expiresAt) }}, for up to {{ made.maxUses }} {{ made.maxUses === 1 ? 'person' : 'people' }}.
            </p>
          </AlertDescription>
        </Alert>

        <section class="space-y-2">
          <h2 class="type-title text-lg">
            Links you've made
          </h2>

          <Alert
            v-if="error"
            variant="destructive"
          >
            <Icon name="lucide:circle-alert" />
            <AlertTitle>Couldn't load invite links</AlertTitle>
            <AlertDescription>{{ getErrorReasons(error)[0] ?? 'Please try again in a moment.' }}</AlertDescription>
          </Alert>

          <div
            v-if="isPending"
            class="flex justify-center py-6"
          >
            <Spinner class="size-6" />
          </div>

          <Empty v-else-if="!invites?.length && !error">
            <EmptyHeader>
              <EmptyMedia variant="icon">
                <Icon name="lucide:link" />
              </EmptyMedia>
              <EmptyTitle>No links yet.</EmptyTitle>
            </EmptyHeader>
          </Empty>

          <ul
            v-else-if="invites?.length"
            class="divide-y divide-border border-2 border-ink bg-card"
          >
            <li
              v-for="invite in invites"
              :key="invite.id"
              class="flex min-h-14 items-center gap-3 px-4 py-2"
              :data-status="invite.status"
            >
              <div class="min-w-0 flex-1">
                <p
                  class="flex flex-wrap items-center gap-2 font-semibold"
                  :class="invite.status !== 'Active' && 'text-muted-foreground'"
                >
                  <span>{{ invite.role === 'Admin' ? 'Admin' : 'Member' }}{{ teamName(invite.teamId) ? `, ${teamName(invite.teamId)}` : '' }}</span>
                  <Badge :variant="statusVariant[invite.status]">
                    {{ statusLabel[invite.status] }}
                  </Badge>
                </p>
                <p class="text-sm text-muted-foreground tabular-nums">
                  {{ invite.uses }} of {{ invite.maxUses }} joined · until {{ df.format(invite.expiresAt) }} · made {{ df.format(invite.createdAt) }}
                </p>
              </div>

              <Button
                v-if="invite.status === 'Active'"
                variant="ghost"
                size="sm"
                class="text-destructive"
                :aria-label="`Stop the link made ${df.format(invite.createdAt)}`"
                @click="askStop(invite)"
              >
                Stop
              </Button>
            </li>
          </ul>
        </section>
      </div>
    </AppPage>

    <Dialog v-model:open="stoppingOpen">
      <DialogContent>
        <DialogHeader>
          <DialogTitle>Stop this link?</DialogTitle>
          <DialogDescription>Nobody else will be able to join using this link. Anyone who already joined will stay in the organization.</DialogDescription>
        </DialogHeader>
        <DialogFooter>
          <Button
            variant="destructive"
            :loading="revoking"
            @click="confirmStop"
          >
            Stop the link
          </Button>
          <Button
            variant="ghost"
            @click="stopping = undefined"
          >
            Keep it
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </TenantAdminGate>
</template>
