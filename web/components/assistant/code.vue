<script setup lang="ts">
// Something to paste somewhere else: an address or a command
const props = defineProps<{ code: string }>()

const { copy, copied, isSupported } = useClipboard({ copiedDuring: 2000 })
// The home page is drawn when the app is built, where there is no clipboard, and the browser has to start with the same
const mounted = useMounted()
</script>

<template>
  <div class="flex items-center gap-2 border border-border bg-muted py-1 ps-3 pe-1 text-foreground">
    <code class="min-w-0 flex-1 py-1 font-mono text-sm wrap-anywhere">{{ props.code }}</code>
    <Button
      v-if="mounted && isSupported"
      variant="ghost"
      size="sm"
      class="shrink-0"
      :aria-label="copied ? 'Copied' : `Copy ${props.code}`"
      @click="copy(props.code)"
    >
      <Icon :name="copied ? 'lucide:check' : 'lucide:copy'" />
      {{ copied ? 'Copied' : 'Copy' }}
    </Button>
  </div>
</template>
