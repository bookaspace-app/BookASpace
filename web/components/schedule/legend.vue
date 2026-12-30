<!-- What the colours of bookings mean, which are the same on the timeline, the calendar and the list -->
<template>
  <ul
    class="flex flex-wrap items-center gap-x-4 gap-y-1 text-sm text-muted-foreground"
    aria-label="Colours"
  >
    <li class="flex items-center gap-1.5">
      <span class="size-3.5 border-2 border-ink bg-ink" />
      Yours
    </li>
    <li class="flex items-center gap-1.5">
      <span class="size-3.5 border-2 border-ink bg-secondary" />
      Booked
    </li>
    <li class="flex items-center gap-1.5">
      <span class="size-3.5 border-2 border-ink bg-primary" />
      Your pick
    </li>
  </ul>
</template>
