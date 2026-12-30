<script setup lang="ts">
import { useQueryClient } from '@tanstack/vue-query'
import { toast } from 'vue-sonner'
import { usePutOrgMe, type MeGetMembership, type MeGetResponse } from '~/api'

type Place = MeGetMembership

const props = defineProps<{ me?: MeGetResponse }>()

const queryClient = useQueryClient()

const places = computed(() => props.me?.memberships ?? [])
// What an organization is given from the account, as the API has it: the name, or the email if there is none
const accountName = computed(() => props.me?.name ?? props.me?.email ?? undefined)
const followsAccount = (place: Place) => place.displayName === accountName.value
// Only somebody who is in, in an organization that is open, can change anything in it
const canChange = (place: Place) => place.status === 'Active' && place.tenantStatus === 'Active'

const changing = ref<string>()
const changeTo = ref('')
const problem = ref<string>()
const vFocus = { mounted: (el: HTMLElement) => el.focus() }
function startChange(place: Place) {
  changing.value = place.tenantSlug
  changeTo.value = place.displayName
  problem.value = undefined
}
function stopChange() {
  focusNext(`#change-name-${changing.value}`)
  changing.value = undefined
}
function takeAccountName() {
  changeTo.value = accountName.value ?? changeTo.value
  problem.value = undefined
}

const { mutateAsync: rename, isPending: saving } = usePutOrgMe()
async function save(place: Place) {
  const displayName = changeTo.value.trim()
  if (displayName.length < 1 || displayName.length > 200) {
    problem.value = 'Name must be between 1 and 200 characters.'
    return
  }

  try {
    await rename({ path: { slug: place.tenantSlug }, body: { displayName } })
    stopChange()
    // It is on their bookings, the list of people and the history too
    await queryClient.invalidateQueries()
    toast.success(`Your name in ${place.tenantName} is now ${displayName}`)
  }
  catch (e) {
    problem.value = getFieldErrors(e)[0]?.message ?? getErrorReasons(e)[0] ?? 'Couldn\'t update your name. Try again.'
  }
}
</script>

<template>
  <section class="space-y-2">
    <h2 class="type-title text-lg">
      Your name in each organization
    </h2>
    <p class="text-sm text-muted-foreground">
      Organizations show the name on your account unless you set a different one here.
    </p>

    <Empty v-if="!places.length">
      <EmptyHeader>
        <EmptyTitle>You haven't joined an organization yet</EmptyTitle>
      </EmptyHeader>
    </Empty>

    <ul
      v-else
      class="divide-y divide-border border-2 border-ink bg-card"
    >
      <li
        v-for="place in places"
        :key="place.tenantSlug"
        class="p-3 ps-4"
      >
        <form
          v-if="changing === place.tenantSlug"
          class="space-y-3 pe-1 pb-1"
          @submit.prevent="save(place)"
          @keydown.esc="stopChange"
        >
          <p class="text-sm font-semibold">
            {{ place.tenantName }}
          </p>
          <div class="flex flex-wrap items-start gap-3">
            <AppField
              v-slot="{ control }"
              :error="problem"
              class="min-w-48 flex-1"
            >
              <Input
                v-bind="control"
                v-model="changeTo"
                v-focus
                :aria-label="`Your name in ${place.tenantName}`"
                autocomplete="name"
                @update:model-value="problem = undefined"
              />
            </AppField>
            <div class="flex gap-2">
              <Button
                type="submit"
                variant="outline"
                :loading="saving"
              >
                Save
              </Button>
              <Button
                variant="ghost"
                @click="stopChange"
              >
                Cancel
              </Button>
            </div>
          </div>
          <Button
            v-if="accountName && changeTo.trim() !== accountName"
            variant="link"
            class="min-h-8 max-w-full text-start whitespace-normal"
            @click="takeAccountName"
          >
            Use my account name, {{ accountName }}
          </Button>
          <p
            v-else-if="accountName"
            class="flex min-h-8 items-center text-sm text-muted-foreground"
          >
            This is your account name. If you change it on your account, it changes here too.
          </p>
        </form>

        <div
          v-else
          class="flex min-h-10 items-center gap-3"
        >
          <div class="min-w-0 flex-1">
            <p class="truncate font-semibold">
              {{ place.displayName }}
            </p>
            <p class="text-sm text-muted-foreground">
              {{ place.tenantName }}, {{ followsAccount(place) ? 'using your account name' : 'using a different name' }}
            </p>
          </div>
          <Button
            v-if="canChange(place)"
            :id="`change-name-${place.tenantSlug}`"
            size="icon"
            variant="ghost"
            :aria-label="`Change your name in ${place.tenantName}`"
            @click="startChange(place)"
          >
            <Icon name="lucide:pencil" />
          </Button>
        </div>
      </li>
    </ul>
  </section>
</template>
