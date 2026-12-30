import type { VariantProps } from 'class-variance-authority'
import { cva } from 'class-variance-authority'

export { default as Badge } from './Badge.vue'

// A label is a colour behind words in ink, with no outline: it can't be pressed, and is on something that has one.
export const badgeVariants = cva(
  'inline-flex w-fit shrink-0 items-center justify-center gap-1 overflow-hidden px-1.5 py-1 forced-colors:border text-xs leading-none font-semibold whitespace-nowrap tabular-nums [&>svg]:pointer-events-none [&>svg]:size-3',
  {
    variants: {
      variant: {
        default: 'bg-primary text-primary-foreground',
        secondary: 'bg-secondary text-secondary-foreground',
        outline: 'bg-muted text-foreground',
        success: 'bg-success/20 text-foreground',
        warning: 'bg-warning text-warning-foreground',
        info: 'bg-info/20 text-foreground',
        destructive: 'bg-destructive/15 text-foreground',
      },
    },
    defaultVariants: {
      variant: 'default',
    },
  },
)
export type BadgeVariants = VariantProps<typeof badgeVariants>
