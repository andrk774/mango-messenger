import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'
import tailwindcss from '@tailwindcss/vite'
import { fileURLToPath, URL } from 'node:url'

export default defineConfig({
  plugins: [{ name: 'sonner-external-css', enforce: 'pre', transform(code, id) {
    if (!id.replaceAll('\\', '/').endsWith('/sonner/dist/index.mjs')) return
    // Keep CSP strict: the exact same CSS is imported as an external stylesheet.
    const injection = /function __insertCSS\(code\) \{[\s\S]*?\n\}/
    if (!injection.test(code)) throw new Error('Sonner CSS injection changed; review the CSP adapter before updating.')
    return { code: code.replace(injection, 'function __insertCSS() {}'), map: null }
  } }, react(), tailwindcss()],
  resolve: { alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) } },
  base: '/web/',
  build: {
    cssCodeSplit: false,
    rollupOptions: { output: {
      entryFileNames: 'landing.js',
      assetFileNames: (asset) => asset.names.some(name => name.endsWith('.css')) ? 'landing.css' : '[name][extname]',
      inlineDynamicImports: true,
    } },
  },
})
