<script setup lang="ts">
// A picture of the page where admins look after people (pages/t/[slug]/admin/members.vue), drawn with HTML
const people = [
  { name: 'Alex Tan', team: 'Operations', admin: true },
  { name: 'Priya Nair', team: 'Science' },
  { name: 'Marcus Lee', team: 'Sports' },
]
</script>

<template>
  <div
    class="border-2 border-ink bg-card"
    role="img"
    aria-label="An organization's people in Book A Space: members in their teams with their roles, an invite link, and a request to join waiting for approval"
  >
    <div class="flex items-center gap-2.5 border-b-2 border-ink px-4 py-3">
      <p class="type-title text-lg">
        People
      </p>
      <Badge variant="secondary">
        4
      </Badge>
    </div>

    <div class="flex items-center gap-3 border-b-2 border-ink bg-muted px-4 py-3 text-sm">
      <Icon
        name="lucide:link"
        class="size-4 shrink-0"
      />
      <span class="min-w-0 flex-1 truncate">bookaspace.app/join/7Kq2…</span>
      <span class="border-2 border-ink bg-card px-2 py-0.5 text-xs font-semibold">Copy</span>
    </div>

    <ul class="divide-y divide-border">
      <li class="flex flex-wrap items-center gap-3 p-4">
        <Avatar class="size-9">
          <AvatarFallback>JO</AvatarFallback>
        </Avatar>
        <div class="min-w-0 flex-1">
          <div class="flex flex-wrap items-center gap-2 font-semibold">
            Jordan Ong
            <Badge variant="warning">
              Pending
            </Badge>
          </div>
          <p class="truncate text-sm text-muted-foreground">
            Joined with the link, for Drama
          </p>
        </div>
        <!-- As the buttons are there, but they are only a picture of them -->
        <span class="solid me-1 bg-card px-3 py-1 text-sm font-semibold [--rest:3px]">Let in</span>
      </li>
      <li
        v-for="person in people"
        :key="person.name"
        class="flex items-center gap-3 p-4"
      >
        <Avatar class="size-9">
          <AvatarFallback>{{ person.name.split(' ').map(part => part[0]).join('') }}</AvatarFallback>
        </Avatar>
        <div class="min-w-0 flex-1">
          <div class="flex flex-wrap items-center gap-2 font-semibold">
            {{ person.name }}
            <Badge
              v-if="person.admin"
              variant="secondary"
            >
              Admin
            </Badge>
          </div>
          <p class="truncate text-sm text-muted-foreground">
            {{ person.team }}
          </p>
        </div>
      </li>
    </ul>
  </div>
</template>
