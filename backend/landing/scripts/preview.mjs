import { createServer } from 'node:http'
import { readFile, readdir } from 'node:fs/promises'
import { randomBytes } from 'node:crypto'
import process from 'node:process'
import { URL } from 'node:url'
const resources = new URL('../../app/src/main/resources/', import.meta.url)
const files = new Map([
  ['/', [new URL('../dist/index.html', import.meta.url), 'text/html']],
  ['/web/landing.js', [new URL('../dist/landing.js', import.meta.url), 'application/javascript']],
  ['/web/landing.css', [new URL('../dist/landing.css', import.meta.url), 'text/css']],
  ['/web/mango-mark.svg', [new URL('web/mango-mark.svg', resources), 'image/svg+xml']],
  ['/web/', [new URL('web/web.html', resources), 'text/html']],
  ['/admin/', [new URL('admin/index.html', resources), 'text/html']],
  ...['gifts.html','gifts-ui.js','gifts-page.js','gifts.css'].map(name => ['/web/'+name, [new URL('web/'+name, resources),name.endsWith('.html')?'text/html':name.endsWith('.css')?'text/css':'application/javascript']]),
])
// Serve only repository-owned top-level web assets for integration previews.
for (const name of await readdir(new URL('web/', resources))) {
  if (!/^[a-z0-9.-]+\.(js|css|svg)$/.test(name)) continue
  if (!files.has('/web/'+name)) files.set('/web/'+name, [new URL('web/'+name, resources), name.endsWith('.css') ? 'text/css' : name.endsWith('.svg') ? 'image/svg+xml' : 'application/javascript'])
}
createServer(async (req, res) => {
  const path = new URL(req.url, 'http://localhost').pathname
  const file = files.get(path)
  if (!file) { res.writeHead(404); res.end(); return }
  const nonce = randomBytes(24).toString('base64')
  res.setHeader('Content-Security-Policy', `default-src 'none'; script-src 'self'; style-src 'self' 'nonce-${nonce}'; connect-src 'self'; frame-src 'self'; worker-src 'self' blob:; img-src 'self' blob: data:; media-src 'self' blob:; base-uri 'none'; frame-ancestors 'none'; form-action 'self'`)
  res.setHeader('Cache-Control', 'no-store')
  res.setHeader('Content-Type', `${file[1]}; charset=utf-8`)
  try { const body = await readFile(file[0], 'utf8'); res.end(path === '/' ? body.replace('MANGO_CSP_NONCE', nonce) : body) }
  catch { res.writeHead(500); res.end('Build the landing page first.') }
}).listen(Number(process.env.PORT || 4187), '127.0.0.1', () => process.stdout.write('Mango homepage preview: http://127.0.0.1:4187/\n'))
