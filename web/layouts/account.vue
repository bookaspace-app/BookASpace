<template>
  <div class="flex min-h-svh flex-col">
    <header class="sticky top-0 z-10 border-b-2 border-ink bg-card">
      <div class="page-width flex h-(--header-height) items-center justify-between gap-3">
        <AppLogo />

        <div class="flex items-center gap-1.5">
          <Button
            as-child
            variant="ghost"
          >
            <NuxtLink
              to="/orgs"
              aria-label="Organizations"
            >
              <Icon name="lucide:building-2" />
              <span class="max-sm:hidden">Organizations</span>
            </NuxtLink>
          </Button>
          <AppColorMode />
          <AccountMenu />
        </div>
      </div>
    </header>

    <main class="page-width max-w-2xl flex-1 py-8 sm:py-10">
      <slot />
    </main>
  </div>
</template>
