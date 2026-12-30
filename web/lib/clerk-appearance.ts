// Clerk draws its own components, and this makes them look like ours. The colours are our CSS variables, which it takes and makes the
// shades it needs of in CSS, so they follow light and dark by themselves.
export const clerkAppearance = {
  variables: {
    // With a unit, as it makes the other sizes with calc(), and a plain 0 there is not a length
    borderRadius: '0rem',
    fontFamily: 'inherit',
    fontFamilyButtons: 'inherit',
    fontSize: '0.875rem',
    colorBackground: 'var(--card)',
    colorForeground: 'var(--card-foreground)',
    colorMuted: 'var(--muted)',
    colorMutedForeground: 'var(--muted-foreground)',
    colorNeutral: 'var(--foreground)',
    colorBorder: 'var(--ink)',
    colorInput: 'var(--card)',
    colorInputForeground: 'var(--card-foreground)',
    colorRing: 'var(--ring)',
    colorPrimary: 'var(--primary)',
    colorPrimaryForeground: 'var(--primary-foreground)',
    colorDanger: 'var(--destructive)',
    colorSuccess: 'var(--success)',
    colorWarning: 'var(--warning)',
  },
  elements: {
    cardBox: { border: '2px solid var(--ink)', boxShadow: 'none' },
    // The faces of a solid (assets/css/solid.css) drawn with a shadow, as Clerk uses ::after of its buttons itself
    formButtonPrimary: {
      'border': '2px solid var(--ink)',
      'boxShadow': '1px 1px 0 var(--primary-under), 2px 2px 0 var(--primary-under), 3px 3px 0 var(--primary-under), 4px 4px 0 var(--ink)',
      '&::after': { display: 'none' },
    },
    // Round whatever the radius is
    avatarBox: { border: '2px solid var(--ink)', borderRadius: 0 },
  },
}
