import type { VariantProps } from 'class-variance-authority'
import { cva } from 'class-variance-authority'

export { default as Alert } from './Alert.vue'
export { default as AlertDescription } from './AlertDescription.vue'
export { default as AlertTitle } from './AlertTitle.vue'

// A band of colour with its icon at the side, and no outline: it is always on something that has one.
export const alertVariants = cva(
  [
    'relative flex w-full flex-col items-start gap-1 bg-[color-mix(in_oklab,var(--tone)_18%,var(--card))] px-4 py-3 text-sm forced-colors:border',
    'has-[>.iconify]:min-h-11 has-[>.iconify]:justify-center has-[>.iconify]:ps-12',
    '[&>.iconify]:absolute [&>.iconify]:start-4 [&>.iconify]:top-3 [&>.iconify]:size-5',
  ],
  {
    variants: {
      variant: {
        default: '[--tone:var(--ink)] bg-secondary',
        info: '[--tone:var(--info)]',
        success: '[--tone:var(--success)]',
        warning: '[--tone:var(--warning)]',
        destructive: '[--tone:var(--destructive)] [&>.iconify]:text-destructive',
      },
    },
    defaultVariants: {
      variant: 'default',
    },
  },
)

export type AlertVariants = VariantProps<typeof alertVariants>
