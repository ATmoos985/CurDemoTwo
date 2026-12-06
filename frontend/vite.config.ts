import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import path from 'node:path';

export default defineConfig({
  plugins: [react()],
  base: '/app/',
  build: {
    target: 'es2022',
    outDir: path.resolve(__dirname, '../src/main/resources/static/app'),
    emptyOutDir: true,
    assetsDir: 'assets',
    rollupOptions: {
      output: {
        manualChunks(id) {
          const normalized = id.replace(/\\/g, '/');
          if (
            normalized.includes('/node_modules/react/') ||
            normalized.includes('/node_modules/react-dom/') ||
            normalized.includes('/node_modules/scheduler/')
          ) {
            return 'react-vendor';
          }
          if (
            normalized.includes('/src/vendor/konva') ||
            normalized.includes('/node_modules/konva/')
          ) {
            return 'konva';
          }
          if (
            normalized.includes('/src/vendor/sheetjs/') ||
            normalized.includes('/node_modules/xlsx/')
          ) {
            return 'xlsx';
          }
          return undefined;
        }
      }
    },
    commonjsOptions: {
      include: [/node_modules/, /src[\\/]vendor[\\/]/],
      transformMixedEsModules: true
    }
  }
});
