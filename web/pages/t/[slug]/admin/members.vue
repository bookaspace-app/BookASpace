<script setup lang="ts">
import type { FormError } from '~/lib/form'
import { useQueryClient } from '@tanstack/vue-query'
import { toast } from 'vue-sonner'
import { useGetOrgMembers, useGetOrgTeams, usePostOrgMembers, usePutOrgMembersById, type OrgMembersMemberResponse } from '~/api'

definePageMeta({
  layout: 'tenant',
})

useHead({ title: 'People' })

type Member = OrgMembersMemberResponse
type Role = Member['role']
type Scope = Member['notificationScope']

const queryClient = useQueryClient()
const { slug, isAdmin } = useTenant()
const pages = useTenantPages()
const path = computed(() => ({ slug: slug.value }))

const showRemoved = ref(false)
const search = ref('')
const { data: members, isPending, error } = useGetOrgMembers(
  { path, query: computed(() => ({ includeRemoved: showRemoved.value })) },
  { query: { enabled: isAdmin } },
)
const { data: teams } = useGetOrgTeams({ path }, { query: { enabled: isAdmin } })

const teamName = (id?: string | null) => (id ? teams.value?.find(u => u.id === id)?.name : undefined)
const NO_TEAM = 'none'
const teamItems = computed(() => [{ label: 'No team', value: NO_TEAM }, ...[...(teams.value ?? [])].sort((a, b) => a.name.localeCompare(b.name)).map(u => ({ label: u.name, value: u.id }))])
const roleItems: Array<{ label: string, value: Role }> = [{ label: 'Member', value: 'Member' }, { label: 'Admin', value: 'Admin' }]
const scopeItems: Array<{ label: string, value: Scope }> = [
  { label: 'Nothing', value: 'None' },
  { label: 'Bookings of their team', value: 'Team' },
  { label: 'Every booking', value: 'All' },
]

const matching = computed(() => {
  const words = search.value.trim().toLowerCase()
  return (members.value ?? []).filter(m => !words || [m.displayName, m.phone, teamName(m.teamId)].some(v => (v ?? '').toLowerCase().includes(words)))
})
const waiting = computed(() => matching.value.filter(m => m.status === 'Pending'))
const others = computed(() => matching.value.filter(m => m.status !== 'Pending'))
const waitingCount = computed(() => (members.value ?? []).filter(m => m.status === 'Pending').length)

const statusVariant = { Active: 'success', Pending: 'warning', Unclaimed: 'outline', Removed: 'destructive' } as const
const statusHint: Record<Member['status'], string> = {
  Active: 'Active',
  Pending: 'Pending approval',
  Unclaimed: 'Invited by phone. Will join once they sign in',
  Removed: 'Removed',
}

const refresh = () => invalidateUnder(queryClient, slug.value, 'members', 'teams')

// What is sent to change somebody is all of it, and this is what it is now with some of it changed
const bodyOf = (m: Member, changes: { membership?: 'In' | 'Removed' } = {}) => ({
  displayName: m.displayName,
  phone: m.phone ?? '',
  teamId: m.teamId ?? null,
  role: m.role,
  notificationScope: m.notificationScope,
  membership: 'In' as 'In' | 'Removed',
  ...changes,
})

const { mutateAsync: update, isPending: updating } = usePutOrgMembersById()
const { mutateAsync: create, isPending: creating } = usePostOrgMembers()
const busy = ref<string>()

/** Lets somebody in, turns them away, removes them or lets them back in: what else is about them stays. */
async function setMembership(member: Member, membership: 'In' | 'Removed', done: string) {
  busy.value = member.id
  try {
    await update({ path: { ...path.value, id: member.id }, body: bodyOf(member, { membership }) })
    toast.success(done)
    removing.value = undefined
    await refresh()
  }
  catch (e) {
    const reason = getErrorReasons(e)[0] ?? 'Something went wrong. Try again.'
    if (removing.value) {
      removeProblem.value = reason
    }
    else {
      toast.error('Couldn\'t do that', { description: reason })
    }
  }
  finally {
    busy.value = undefined
  }
}

// Removing asks first
const removing = ref<Member>()
const removingOpen = computed({
  get: () => !!removing.value,
  set: (open: boolean) => {
    if (!open) {
      removing.value = undefined
    }
  },
})
const removeProblem = ref<string>()
function askRemove(member: Member) {
  removing.value = member
  removeProblem.value = undefined
}
async function confirmRemove() {
  if (removing.value) {
    await setMembership(removing.value, 'Removed', `${removing.value.displayName} removed`)
  }
}

// Adding somebody by phone, and changing somebody, in the same form
const form = useTemplateRef('form')
const editing = ref(false)
const editingMember = ref<Member>()
const formProblem = ref<string>()
const state = reactive({ displayName: '', phone: '', team: NO_TEAM, role: 'Member' as Role, notificationScope: 'None' as Scope })

function startAdd() {
  editingMember.value = undefined
  formProblem.value = undefined
  Object.assign(state, { displayName: '', phone: '', team: NO_TEAM, role: 'Member', notificationScope: 'None' })
  editing.value = true
}

function startEdit(member: Member) {
  editingMember.value = member
  formProblem.value = undefined
  Object.assign(state, { displayName: member.displayName, phone: member.phone ?? '', team: member.teamId ?? NO_TEAM, role: member.role, notificationScope: member.notificationScope })
  editing.value = true
}

function closeForm() {
  editing.value = false
}

// A person who hasn't signed in is found by their phone number, so it can't be left out
const phoneRequired = computed(() => !editingMember.value || editingMember.value.status === 'Unclaimed')

function validate(values: typeof state): FormError[] {
  const errors: FormError[] = []
  if (values.displayName.trim().length < 1 || values.displayName.trim().length > 200) {
    errors.push({ name: 'displayName', message: 'The name has to be between 1 and 200 characters.' })
  }

  if (phoneRequired.value && !values.phone.trim()) {
    errors.push({ name: 'phone', message: 'A phone number is needed, since sign-in matches them on it.' })
  }

  return errors
}

const fields = new Set(['displayName', 'phone', 'teamId', 'role', 'notificationScope'])
async function submit() {
  formProblem.value = undefined
  const body = {
    displayName: state.displayName.trim(),
    phone: state.phone.trim(),
    teamId: state.team === NO_TEAM ? null : state.team,
    role: state.role,
    notificationScope: state.notificationScope,
  }
  try {
    if (editingMember.value) {
      await update({ path: { ...path.value, id: editingMember.value.id }, body: { ...body, membership: editingMember.value.status === 'Removed' ? 'Removed' : 'In' } })
    }
    else {
      await create({ path: path.value, body })
    }

    editing.value = false
    await refresh()
  }
  catch (e) {
    const problems = getFieldErrors(e)
    const onFields = problems.filter(p => fields.has(String(p.name)))
    if (onFields.length) {
      form.value?.setErrors(onFields)
    }

    // What isn't about a field, such as the last admin not being made a member
    const general = problems.filter(p => !fields.has(String(p.name))).map(p => p.message)
    if (general.length || !onFields.length) {
      formProblem.value = general[0] ?? 'Something went wrong. Try again.'
    }
  }
}

const initials = (name: string) => name.split(/\s+/).filter(Boolean).slice(0, 2).map(w => w[0]!.toUpperCase()).join('')
</script>

<template>
  <TenantAdminGate>
    <AppPage
      :tabs="pages.people.value"
      :count="members?.length"
    >
      <template #tools>
        <div class="relative min-w-40 flex-1 @5xl:max-w-72">
          <Icon
            name="lucide:search"
            class="pointer-events-none absolute top-1/2 left-3 size-4 -translate-y-1/2"
          />
          <Input
            v-model="search"
            placeholder="Name, phone or team"
            aria-label="Search people"
            class="pl-9"
          />
        </div>
        <AppSwitchField
          v-model="showRemoved"
          label="Show removed"
        />
      </template>

      <template #actions>
        <Button @click="startAdd">
          <Icon name="lucide:user-plus" />
          <span class="max-sm:sr-only">Add</span>
        </Button>
      </template>

      <div>
        <Alert
          v-if="waitingCount"
          variant="warning"
          class="bleed w-auto"
        >
          <Icon name="lucide:hourglass" />
          <AlertTitle>{{ waitingCount === 1 ? 'Somebody is waiting to be let in' : `${waitingCount} people are waiting to be let in` }}</AlertTitle>
          <AlertDescription>They joined using an invite link and need approval before they can view or book facilities.</AlertDescription>
        </Alert>

        <Alert
          v-if="error"
          variant="destructive"
          class="bleed w-auto"
        >
          <Icon name="lucide:circle-alert" />
          <AlertTitle>Couldn't load members</AlertTitle>
          <AlertDescription>{{ getErrorReasons(error)[0] ?? 'Please try again in a moment.' }}</AlertDescription>
        </Alert>

        <div
          v-if="isPending"
          class="flex justify-center py-6"
        >
          <Spinner class="size-6" />
        </div>

        <Empty v-else-if="!matching.length && !error">
          <EmptyHeader>
            <EmptyTitle>{{ search.trim() ? 'Nobody matches.' : 'There is nobody yet.' }}</EmptyTitle>
            <EmptyDescription v-if="!search.trim()">
              Share an invite link or add members by their phone number.
            </EmptyDescription>
          </EmptyHeader>
        </Empty>

        <ul
          v-if="matching.length"
          class="bleed divide-y divide-border border-y border-border first:border-t-0"
        >
          <li
            v-for="member in [...waiting, ...others]"
            :key="member.id"
            class="flex flex-wrap items-center gap-3 px-(--gutter) py-1.5"
            :data-status="member.status"
          >
            <Avatar
              class="size-8"
              aria-hidden="true"
            >
              <AvatarFallback>{{ initials(member.displayName) }}</AvatarFallback>
            </Avatar>

            <!-- Under each other, or side by side where there is room -->
            <div class="min-w-0 flex-1 lg:flex lg:items-center lg:gap-6">
              <p class="flex min-w-0 flex-wrap items-center gap-2 font-semibold lg:flex-1">
                <span
                  class="truncate"
                  data-testid="member-name"
                >{{ member.displayName }}</span>
                <Badge
                  :variant="statusVariant[member.status]"
                  :title="statusHint[member.status]"
                >
                  {{ member.status }}
                </Badge>
                <Badge
                  v-if="member.role === 'Admin'"
                  variant="secondary"
                >
                  Admin
                </Badge>
              </p>
              <p class="truncate text-sm text-muted-foreground lg:grid lg:w-96 lg:shrink-0 lg:grid-cols-[10rem_1fr]">
                <span
                  v-if="member.phone"
                  class="tabular-nums"
                >{{ member.phone }}</span>
                <span
                  v-if="member.phone && teamName(member.teamId)"
                  class="lg:hidden"
                >{{ ' · ' }}</span>
                <span
                  v-if="teamName(member.teamId)"
                  class="lg:col-start-2 lg:truncate"
                >{{ teamName(member.teamId) }}</span>
                <span v-if="!member.phone && !teamName(member.teamId)">No phone or team</span>
              </p>
            </div>

            <div
              class="flex items-center justify-end gap-2 lg:w-44"
              :class="member.status === 'Pending' && 'max-sm:w-full max-sm:justify-start max-sm:ps-12'"
            >
              <template v-if="member.status === 'Pending'">
                <Button
                  size="sm"
                  variant="outline"
                  :loading="busy === member.id && updating"
                  :aria-label="`Let ${member.displayName} in`"
                  @click="setMembership(member, 'In', `${member.displayName} approved`)"
                >
                  Let in
                </Button>
                <Button
                  size="sm"
                  variant="ghost"
                  :aria-label="`Turn ${member.displayName} away`"
                  @click="askRemove(member)"
                >
                  Turn away
                </Button>
              </template>

              <Button
                v-else-if="member.status === 'Removed'"
                size="sm"
                variant="secondary"
                :loading="busy === member.id && updating"
                :aria-label="`Let ${member.displayName} back in`"
                @click="setMembership(member, 'In', `${member.displayName} restored`)"
              >
                Let back in
              </Button>

              <template v-else>
                <Button
                  size="icon"
                  variant="ghost"
                  :aria-label="`Change ${member.displayName}`"
                  @click="startEdit(member)"
                >
                  <Icon name="lucide:pencil" />
                </Button>
                <Button
                  size="icon"
                  variant="ghost"
                  class="text-destructive"
                  :aria-label="`Remove ${member.displayName}`"
                  @click="askRemove(member)"
                >
                  <Icon name="lucide:user-x" />
                </Button>
              </template>
            </div>
          </li>
        </ul>
      </div>
    </AppPage>

    <Dialog v-model:open="editing">
      <DialogContent>
        <DialogHeader>
          <DialogTitle>{{ editingMember ? `Edit ${editingMember.displayName}` : 'Add member' }}</DialogTitle>
          <DialogDescription :class="editingMember && 'sr-only'">
            {{ editingMember ? 'Their name, phone number, team and role in this organization.' : 'People can also join using an invite link without needing their phone number added first.' }}
          </DialogDescription>
        </DialogHeader>

        <AppForm
          ref="form"
          :state="state"
          :validate="validate"
          class="space-y-5"
          @submit="submit"
        >
          <Alert
            v-if="formProblem"
            variant="destructive"
          >
            <Icon name="lucide:circle-alert" />
            <AlertDescription>{{ formProblem }}</AlertDescription>
          </Alert>

          <AppField
            v-slot="{ control }"
            label="Name"
            name="displayName"
            required
          >
            <Input
              v-bind="control"
              v-model="state.displayName"
              placeholder="Sam Lee Tan"
            />
          </AppField>

          <AppField
            v-slot="{ control }"
            label="Phone number"
            name="phone"
            :required="phoneRequired"
            description="Include the country code (e.g. +65), or enter a local number for this organization's country."
          >
            <Input
              v-bind="control"
              v-model="state.phone"
              inputmode="tel"
              placeholder="9123 4567"
            />
          </AppField>

          <div class="grid gap-5 sm:grid-cols-2">
            <AppField
              v-slot="{ control }"
              label="Team"
              name="teamId"
            >
              <Select v-model="state.team">
                <SelectTrigger
                  v-bind="control"
                  class="w-full"
                >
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
              label="Role"
              name="role"
            >
              <Select v-model="state.role">
                <SelectTrigger
                  v-bind="control"
                  class="w-full"
                >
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
          </div>

          <AppField
            v-slot="{ control }"
            label="Tell them about"
            name="notificationScope"
            description="Sent via Telegram once they connect their account."
          >
            <Select v-model="state.notificationScope">
              <SelectTrigger
                v-bind="control"
                class="w-full"
              >
                <SelectValue />
              </SelectTrigger>
              <SelectContent>
                <SelectItem
                  v-for="item in scopeItems"
                  :key="item.value"
                  :value="item.value"
                >
                  {{ item.label }}
                </SelectItem>
              </SelectContent>
            </Select>
          </AppField>

          <DialogFooter>
            <Button
              type="submit"
              :loading="creating || updating"
            >
              {{ editingMember ? 'Save' : 'Add' }}
            </Button>
            <Button
              variant="ghost"
              @click="closeForm"
            >
              Cancel
            </Button>
          </DialogFooter>
        </AppForm>
      </DialogContent>
    </Dialog>

    <Dialog v-model:open="removingOpen">
      <DialogContent>
        <DialogHeader>
          <DialogTitle>{{ removing?.status === 'Pending' ? `Turn ${removing.displayName} away?` : `Remove ${removing?.displayName ?? 'them'}?` }}</DialogTitle>
          <DialogDescription>
            {{ removing?.status === 'Pending' ? 'They won\'t be notified, but can request to join again using an invite link.' : 'They will lose access immediately. Their past bookings stay, and you can let them back in later.' }}
          </DialogDescription>
        </DialogHeader>

        <Alert
          v-if="removeProblem"
          variant="destructive"
        >
          <Icon name="lucide:circle-alert" />
          <AlertDescription>{{ removeProblem }}</AlertDescription>
        </Alert>

        <DialogFooter>
          <Button
            variant="destructive"
            :loading="updating"
            @click="confirmRemove"
          >
            {{ removing?.status === 'Pending' ? 'Turn away' : 'Remove' }}
          </Button>
          <Button
            variant="ghost"
            @click="removing = undefined"
          >
            Cancel
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  </TenantAdminGate>
</template>
