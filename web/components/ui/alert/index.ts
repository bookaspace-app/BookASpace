import type { VariantProps } from 'class-variance-authority'
import { cva } from 'class-variance-authority'

export { default as Alert } from './Alert.vue'
export { default as AlertDescription } from './AlertDescription.vue'
export { default as AlertTitle } from './AlertTitle.vue'

// Like a sign: the icon is on a block of colour at the side, and the words are on the paper. The icon is an <Icon>, which is a
// <span class="iconify">, and without one there is no block.
export const alertVariants = cva(
  [
    'relative flex w-full flex-col items-start gap-1 border-2 border-ink bg-card px-4 py-3 text-sm',
    'has-[>.iconify]:min-h-12 has-[>.iconify]:justify-center has-[>.iconify]:ps-16',
    'has-[>.iconify]:before:absolute has-[>.iconify]:before:inset-y-0 has-[>.iconify]:before:start-0 has-[>.iconify]:before:w-12 has-[>.iconify]:before:border-e-2 has-[>.iconify]:before:border-ink has-[>.iconify]:before:bg-(--sign)',
    '[&>.iconify]:absolute [&>.iconify]:start-3 [&>.iconify]:top-3 [&>.iconify]:size-5.5 [&>.iconify]:text-(--on-sign)',
  ],
  {
    variants: {
      variant: {
        default: '[--on-sign:var(--secondary-foreground)] [--sign:var(--secondary)]',
        info: '[--on-sign:var(--info-foreground)] [--sign:var(--info)]',
        success: '[--on-sign:var(--success-foreground)] [--sign:var(--success)]',
        warning: '[--on-sign:var(--warning-foreground)] [--sign:var(--warning)]',
        destructive: '[--on-sign:var(--destructive-foreground)] [--sign:var(--destructive)]',
      },
    },
    defaultVariants: {
      variant: 'default',
    },
  },
)

export type AlertVariants = VariantProps<typeof alertVariants>
