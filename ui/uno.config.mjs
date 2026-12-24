import presetHaloDesignTokens from '@halo-dev/design-tokens/unocss'
import formkitVariants from '@formkit/themes/unocss'
import { defineConfig, presetWind4, transformerCompileClass } from 'unocss'

const haloDesignTokens = presetHaloDesignTokens({ preset: 'wind4' })

const tokenColor = (name) => `var(--ui-color-${name})`
const mixToken = (name, percent, base) =>
  `color-mix(in oklab, ${tokenColor(name)} ${percent}%, ${base})`
const foreground = tokenColor('foreground')

const legacyGray = {
  50: tokenColor('surface-subtle'),
  100: tokenColor('surface-muted'),
  200: tokenColor('border'),
  300: tokenColor('border-strong'),
  400: tokenColor('foreground-subtle'),
  500: tokenColor('foreground-muted'),
  600: mixToken('foreground-muted', 50, tokenColor('foreground-secondary')),
  700: tokenColor('foreground-secondary'),
  800: `color-mix(in oklab, ${foreground} 88%, ${tokenColor('foreground-secondary')})`,
  900: foreground,
  950: foreground,
}

const legacyState = (name) => ({
  50: mixToken(name, 12, 'transparent'),
  100: mixToken(name, 12, 'transparent'),
  200: mixToken(name, 30, 'transparent'),
  300: mixToken(name, 45, 'transparent'),
  400: mixToken(name, 65, 'transparent'),
  500: tokenColor(name),
  600: mixToken(name, 88, foreground),
  700: mixToken(name, 60, foreground),
  800: mixToken(name, 50, foreground),
  900: mixToken(name, 42, foreground),
  950: mixToken(name, 36, foreground),
})

const legacyLink = {
  50: mixToken('primary', 12, 'transparent'),
  100: mixToken('primary', 12, 'transparent'),
  200: mixToken('primary', 30, 'transparent'),
  300: mixToken('primary', 45, 'transparent'),
  400: mixToken('primary', 65, 'transparent'),
  500: tokenColor('primary'),
  600: mixToken('primary', 52, foreground),
  700: mixToken('primary', 40, foreground),
  800: mixToken('primary', 36, foreground),
  900: mixToken('primary', 32, foreground),
}

export default defineConfig({
  presets: [
    presetWind4({
      dark: { dark: '[data-theme="dark"]' },
      variablePrefix: 'ai-foundation-',
      preflights: { reset: false },
    }),
    haloDesignTokens,
    formkitVariants(),
  ],
  theme: {
    animation: {
      keyframes: {
        'ai-foundation-spin': '{from{transform:rotate(0deg)}to{transform:rotate(360deg)}}',
      },
    },
    colors: {
      white: tokenColor('surface'),
      gray: legacyGray,
      slate: legacyGray,
      red: legacyState('danger'),
      rose: legacyState('danger'),
      green: legacyState('success'),
      emerald: legacyState('success'),
      orange: legacyState('warning'),
      amber: legacyState('warning'),
      yellow: legacyState('warning'),
      sky: legacyState('info'),
      cyan: legacyState('info'),
      teal: legacyLink,
      blue: { ...legacyLink, 950: foreground },
    },
  },
  outputToCssLayers: {
    cssLayerName: (layer) => `halo-plugins.ai-foundation.${layer}`,
  },
  transformers: [transformerCompileClass()],
  shortcuts: {
    'select-default':
      'h-8 rounded-md bg-white text-xs text-gray-700 outline-none transition !border !border-gray-200 !border-solid !py-0 !pl-2 !pr-10 focus:ring-2 focus:ring-blue-500/10 focus:!border-blue-500',
    'select-workbench':
      'h-8 rounded-md text-xs text-slate-700 outline-none transition !border !border-slate-200 !border-solid !bg-white !py-0 !pl-2 !pr-10 focus:!border-teal-400 focus:!ring-3 focus:!ring-teal-500/10',
  },
})
