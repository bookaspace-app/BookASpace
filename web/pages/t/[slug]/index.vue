<script setup lang="ts">
import { useGetOrgFacilitiesBookable } from '~/api'
import type { Slot } from '~/lib/slots'

definePageMeta({
  layout: 'tenant',
})

useHead({ title: 'Timeline' })

const router = useRouter()
const { slug, org, isAdmin, timeZone, path } = useTenant()
const pages = useTenantPages()
const basket = useTenantBasket()
const { firstDay, days } = useTimelineWindow(timeZone)

const { data: facilities, isPending } = useGetOrgFacilitiesBookable({ path: computed(() => ({ slug: slug.value })) })
const picked = shallowRef<Slot>()
const { bookings, unknown, error } = useTenantBookingsAround(firstDay, days, picked)
const entries = useTenantEntries(bookings)

// It says that there are no facilities as well
const checklist = useTemplateRef<{ shown: boolean }>('checklist')
const empty = computed(() => {
  if (!isAdmin.value) return 'No facilities to book'
  return checklist.value?.shown ? undefined : 'No facilities yet'
})
</script>

<template>
  <ScheduleTimeline
    v-model:picked="picked"
    :tabs="pages.bookings.value"
    :book-path="path('book')"
    :bookings="entries"
    :unknown="unknown"
    :facilities="facilities ?? []"
    :time-zone="timeZone"
    :slot-minutes="org?.slotMinutes ?? 30"
    :queued="basket.slots.value"
    :loading="isPending"
    :error="error"
    :empty="empty"
    @add="basket.add([$event])"
    @next="router.push(path('book', 'confirm'))"
  >
    <template #top>
      <TenantSetupChecklist
        v-if="isAdmin"
        ref="checklist"
      />
      <TenantWelcome v-else-if="facilities?.length" />
    </template>

    <template
      v-if="isAdmin"
      #empty
    >
      <Button as-child>
        <NuxtLink :to="path('admin', 'facilities')">Add facilities</NuxtLink>
      </Button>
    </template>
  </ScheduleTimeline>
</template>
