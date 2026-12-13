import presetHaloDesignTokens from '@halo-dev/design-tokens/unocss'
import formkitVariants from '@formkit/themes/unocss'
import { defineConfig, presetWind4, transformerCompileClass } from 'unocss'

const haloDesignTokens = presetHaloDesignTokens({ preset: 'wind4' })
const { gray, red, green, orange, sky, teal, blue } = haloDesignTokens.theme.colors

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
      white: 'var(--ui-color-surface)',
      slate: gray,
      rose: red,
      emerald: green,
      amber: orange,
      cyan: sky,
      // The Halo compatibility palette only covers the steps used by the host.
      // Extend the missing teal and blue steps so plugin classes never fall back
      // to UnoCSS's built-in palette and break in the dark appearance.
      teal: {
        ...teal,
        100: 'color-mix(in oklab, var(--ui-color-primary) 12%, transparent)',
        200: 'color-mix(in oklab, var(--ui-color-primary) 30%, transparent)',
        300: 'color-mix(in oklab, var(--ui-color-primary) 45%, transparent)',
        400: 'color-mix(in oklab, var(--ui-color-primary) 65%, transparent)',
      },
      blue: {
        ...blue,
        950: 'var(--ui-color-foreground)',
      },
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
