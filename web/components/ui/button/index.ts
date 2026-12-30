import type { VariantProps } from 'class-variance-authority'
import { cva } from 'class-variance-authority'

export { default as Button } from './Button.vue'

/*
 * What to press next stands off the page (see assets/css/solid.css): `default`, of which a page has one, and `destructive`. The others are
 * flat: `outline` for what is beside it, which lifts when it is pointed at, `secondary` in a row of tools, and `ghost` down a list.
 */
export const buttonVariants = cva(
  'inline-flex shrink-0 items-center justify-center gap-2 whitespace-nowrap font-semibold disabled:pointer-events-none disabled:text-muted-foreground aria-disabled:pointer-events-none aria-invalid:border-destructive [&_svg]:pointer-events-none [&_svg]:shrink-0 [&_svg:not([class*=\'size-\'])]:size-4',
  {
    variants: {
      variant: {
        default: 'solid solid-primary bg-primary text-primary-foreground hover:bg-[color-mix(in_oklab,var(--primary),white_18%)] disabled:bg-transparent',
        destructive: 'solid solid-destructive bg-destructive text-destructive-foreground hover:bg-[color-mix(in_oklab,var(--destructive),white_12%)] disabled:bg-transparent',
        outline: 'solid solid-lift bg-card text-foreground hover:bg-accent disabled:bg-transparent',
        secondary: 'border-2 border-ink bg-card text-foreground hover:bg-accent disabled:border-dashed disabled:border-muted-foreground disabled:bg-transparent',
        ghost: 'border-2 border-transparent hover:bg-accent hover:text-accent-foreground',
        link: 'text-foreground underline decoration-primary decoration-2 underline-offset-4 hover:decoration-4',
      },
      size: {
        'default': 'h-10 px-4 text-sm has-[>svg]:px-3 [--rest:4px]',
        'xs': 'h-7 gap-1 px-2 text-xs [--rest:3px] [&_svg:not([class*=\'size-\'])]:size-3.5',
        'sm': 'h-8 gap-1.5 px-3 text-sm [--rest:3px] has-[>svg]:px-2.5',
        'lg': 'h-11 px-6 text-base [--rest:5px] has-[>svg]:px-5',
        'icon': 'size-10 [--rest:4px]',
        'icon-xs': 'size-7 [--rest:3px] [&_svg:not([class*=\'size-\'])]:size-3.5',
        'icon-sm': 'size-8 [--rest:3px]',
        'icon-lg': 'size-12 [--rest:6px]',
      },
    },
    compoundVariants: [
      // Words in a line of text
      { variant: 'link', class: 'h-auto px-0 has-[>svg]:px-0' },
    ],
    defaultVariants: {
      variant: 'default',
      size: 'default',
    },
  },
)
export type ButtonVariants = VariantProps<typeof buttonVariants>
