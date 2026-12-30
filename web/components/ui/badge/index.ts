import type { VariantProps } from 'class-variance-authority'
import { cva } from 'class-variance-authority'

export { default as Badge } from './Badge.vue'

// A label is flat: it can't be pressed. The words stay in the ink, and the colour is behind them.
export const badgeVariants = cva(
  'inline-flex w-fit shrink-0 items-center justify-center gap-1 overflow-hidden border px-1.5 py-0.5 text-xs leading-none font-semibold whitespace-nowrap tabular-nums [&>svg]:pointer-events-none [&>svg]:size-3',
  {
    variants: {
      variant: {
        default: 'border-ink bg-primary text-primary-foreground',
        secondary: 'border-ink bg-secondary text-secondary-foreground',
        outline: 'border-ink bg-card text-foreground',
        success: 'border-success bg-success/15 text-foreground',
        warning: 'border-ink bg-warning text-warning-foreground',
        info: 'border-info bg-info/15 text-foreground',
        destructive: 'border-destructive bg-destructive/12 text-foreground',
      },
    },
    defaultVariants: {
      variant: 'default',
    },
  },
)
export type BadgeVariants = VariantProps<typeof badgeVariants>
