import { defineConfig } from 'vitest/config';

// The example sources live outside this workspace. Resolve Angular from the shared toolchain.
export default defineConfig({
  resolve: {
    dedupe: ['@angular/core', '@angular/common', '@angular/compiler', '@angular/platform-browser'],
  },
});
