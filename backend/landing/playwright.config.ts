import { defineConfig } from '@playwright/test'
export default defineConfig({
  testDir: './tests', workers: 1, reporter: 'list',
  use: { baseURL: 'http://127.0.0.1:4187', launchOptions: { executablePath: process.env.CHROME_PATH || 'C:/Program Files/Google/Chrome/Application/chrome.exe' }, screenshot: 'only-on-failure' },
  webServer: { command: 'npm run preview', url: 'http://127.0.0.1:4187', reuseExistingServer: false },
})
