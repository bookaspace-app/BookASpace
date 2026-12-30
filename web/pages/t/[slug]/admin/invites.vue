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

const statusLabel = { Active: 'Active', Expired: 'Expired', Revoked: 'Revoked', UsedUp: 'Used up' } as const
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
    errors.push({ name: 'expiresInDays', message: 'Enter 1 to 30 days.' })
  }

  if (!Number.isInteger(values.maxUses) || values.maxUses < 1 || values.maxUses > 100) {
    errors.push({ name: 'maxUses', message: 'Enter 1 to 100 people.' })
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
      problem.value = getErrorReasons(e)[0] ?? 'Couldn\'t create the link. Try again.'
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
    toast.success('Link revoked')
    stopping.value = undefined
    await refresh()
  }
  catch (e) {
    toast.error('Couldn\'t revoke the link', { description: getErrorReasons(e)[0] ?? 'Try again.' })
  }
}
</script>

<template>
  <TenantAdminGate>
    <AppPage :tabs="pages.people.value">
      <div class="grid max-w-3xl items-start gap-x-8 gap-y-6 xl:max-w-none xl:grid-cols-[26rem_minmax(0,1fr)]">
        <p class="text-sm text-muted-foreground xl:col-span-2">
          <template v-if="settings?.requireApproval">
            Send an invite link to anyone who should join. They can create an account when they open it, and they can book once an admin approves them.
          </template>
          <template v-else>
            Send an invite link to anyone who should join. They can create an account when they open it, and they can book as soon as they join.
          </template>
        </p>

        <section class="space-y-4 xl:row-span-2">
          <h2 class="type-title text-lg">
            Create a link
          </h2>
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
                label="Role"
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
                label="Team"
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
                label="Valid for (days)"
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
              Create link
            </Button>
          </AppForm>
        </section>

        <Alert
          v-if="made"
          ref="madeAlert"
          variant="success"
          class="scroll-my-6 gap-3 pe-5 pb-5"
          data-testid="new-link"
        >
          <Icon name="lucide:check" />
          <AlertTitle class="type-title text-xl">
            Copy this link
          </AlertTitle>
          <AlertDescription class="w-full space-y-4">
            <p>
              Copy it now, because it is shown only once. If you lose it, create a new one.
            </p>
            <div class="flex flex-wrap gap-3">
              <Input
                ref="madeLink"
                :model-value="made.link"
                class="min-w-48 flex-1 font-semibold"
                readonly
                aria-label="Invite link"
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
              For {{ made.role === 'Admin' ? 'admins' : 'members' }}{{ made.team ? ` in ${made.team}` : '' }}. Valid until {{ df.format(made.expiresAt) }} for up to {{ made.maxUses }} {{ made.maxUses === 1 ? 'person' : 'people' }}.
            </p>
          </AlertDescription>
        </Alert>

        <section class="space-y-2">
          <h2 class="type-title text-lg">
            Your links
          </h2>

          <Alert
            v-if="error"
            variant="destructive"
          >
            <Icon name="lucide:circle-alert" />
            <AlertTitle>Couldn't load invite links</AlertTitle>
            <AlertDescription>{{ getErrorReasons(error)[0] ?? 'Try again in a moment.' }}</AlertDescription>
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
              <EmptyTitle>No links yet</EmptyTitle>
            </EmptyHeader>
          </Empty>

          <ul
            v-else-if="invites?.length"
            class="divide-y divide-border border-y border-border"
          >
            <li
              v-for="invite in invites"
              :key="invite.id"
              class="flex min-h-14 items-center gap-3 py-2"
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
                  {{ invite.uses }} of {{ invite.maxUses }} joined. Created {{ df.format(invite.createdAt) }}, valid until {{ df.format(invite.expiresAt) }}.
                </p>
              </div>

              <Button
                v-if="invite.status === 'Active'"
                variant="ghost"
                size="sm"
                class="text-destructive"
                :aria-label="`Revoke the link created ${df.format(invite.createdAt)}`"
                @click="askStop(invite)"
              >
                Revoke
              </Button>
            </li>
          </ul>
        </section>
      </div>
    </AppPage>

    <Dialog v-model:open="stoppingOpen">
      <DialogContent>
        <DialogHeader>
          <DialogTitle>Revoke this link?</DialogTitle>
          <DialogDescription>Nobody else can join with it. People who have already joined stay in the organization.</DialogDescription>
        </DialogHeader>
        <DialogFooter>
          <Button
            variant="destructive"
            :loading="revoking"
            @click="confirmStop"
          >
            Revoke link
          </Button>
          <Button
            variant="ghost"
            @click="stopping = undefined"
          >
            Keep link
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </TenantAdminGate>
</template>
