<script setup lang="ts">
import { useGetMe, type MeGetMembership } from '~/api'

definePageMeta({
  layout: 'account',
})

useHead({ title: 'Your organizations' })

type Place = MeGetMembership

const { data: me, isPending } = useGetMe()
const lastOrganization = useLocalStorage<string | null>('bookaspace:last-organization', null)

const places = computed(() => me.value?.memberships ?? [])

// Where somebody can go: to what they can use, and to where they are told why they can't, for an organization that is to be deleted or paused
const leadsSomewhere = (place: Place) => place.status === 'Active'

const deletedOn = (date?: Date | null) => (date ? new Intl.DateTimeFormat('en-SG', { dateStyle: 'medium' }).format(date) : undefined)

function describe(place: Place) {
  if (place.status === 'Active' && place.tenantStatus === 'PendingDeletion') {
    const day = deletedOn(place.deleteAfter)
    return `To be deleted${day ? `, on ${day} at the earliest` : ''}`
  }

  return `${place.role} · ${place.displayName}`
}

function remember(place: Place) {
  if (place.status === 'Active' && place.tenantStatus === 'Active') {
    lastOrganization.value = place.tenantSlug
  }
}
</script>

<template>
  <div class="space-y-8">
    <div>
      <h1 class="type-display text-3xl">
        Your organizations
      </h1>
      <p class="mt-2 text-muted-foreground">
        Choose an organization to open, or create a new one below.
      </p>
    </div>

    <div
      v-if="isPending"
      class="space-y-5"
    >
      <Skeleton
        v-for="n in 2"
        :key="n"
        class="h-20 w-full"
      />
    </div>

    <template v-else>
      <!-- The ones that can be gone into are solids, and one that they are waiting for is still only pencilled in -->
      <ul
        v-if="places.length"
        class="space-y-5 pe-1.5"
      >
        <li
          v-for="place in places"
          :key="place.tenantSlug"
        >
          <NuxtLink
            v-if="leadsSomewhere(place)"
            :to="`/t/${place.tenantSlug}`"
            class="solid solid-lift flex min-h-20 items-stretch bg-card hover:bg-accent"
            @click="remember(place)"
          >
            <span
              class="flex w-14 shrink-0 items-center justify-center border-e-2 border-ink sm:w-18"
              :class="place.tenantStatus === 'Active' ? 'bg-primary text-primary-foreground' : 'bg-secondary'"
            >
              <Icon
                :name="place.tenantStatus === 'PendingDeletion' ? 'lucide:trash-2' : 'lucide:building-2'"
                class="size-6"
              />
            </span>
            <span class="flex min-w-0 flex-1 flex-col justify-center gap-0.5 px-4 py-3">
              <span class="flex flex-wrap items-center gap-x-2 gap-y-1">
                <span class="type-title min-w-0 text-lg wrap-break-word">{{ place.tenantName }}</span>
                <Badge
                  v-if="place.tenantStatus === 'Suspended'"
                  variant="secondary"
                >
                  Suspended
                </Badge>
              </span>
              <span class="text-sm text-muted-foreground wrap-break-word">{{ describe(place) }}</span>
            </span>
            <Icon
              name="lucide:chevron-right"
              class="me-4 size-5 shrink-0 self-center"
            />
          </NuxtLink>

          <div
            v-else
            class="flex min-h-20 items-stretch border-2 border-dashed border-muted-foreground bg-card"
          >
            <span class="hatched flex w-14 shrink-0 items-center justify-center border-e-2 border-dashed border-muted-foreground sm:w-18">
              <Icon
                name="lucide:hourglass"
                class="size-6"
              />
            </span>
            <span class="flex min-w-0 flex-1 flex-col items-start justify-center gap-1 px-4 py-3">
              <span class="type-title text-lg wrap-break-word">{{ place.tenantName }}</span>
              <Badge variant="warning">Waiting for approval</Badge>
            </span>
          </div>
        </li>
      </ul>

      <Empty v-else>
        <EmptyHeader>
          <EmptyMedia variant="icon">
            <Icon
              name="lucide:building-2"
              class="size-6"
            />
          </EmptyMedia>
          <EmptyTitle>No organizations yet</EmptyTitle>
          <EmptyDescription>Create one for your team, or join with an invite link.</EmptyDescription>
        </EmptyHeader>
      </Empty>

      <Button
        as-child
        :variant="places.length ? 'outline' : 'default'"
      >
        <NuxtLink to="/onboarding">
          <Icon name="lucide:plus" />
          Create or join an organization
        </NuxtLink>
      </Button>
    </template>
  </div>
</template>
