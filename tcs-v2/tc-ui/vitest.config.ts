import react from '@vitejs/plugin-react';
import { defineConfig } from 'vitest/config';

export default defineConfig({
  plugins: [react()],
  test: {
    environment: 'jsdom',
    setupFiles: ['./src/test/unit/setup.ts'],
    include: ['./src/test/unit/**/*.test.ts', './src/test/unit/**/*.test.tsx'],
    clearMocks: true,
    testTimeout: 10_000,
  },
});
