// Serves the built app (dist/) like the backend's WebFilters does: files as they are, index.html for app paths.
// Requests to the API paths answer 502, so a test that forgot to mock one fails loudly.
// Usage: node static-server.mjs <dir> <port>
import { createServer } from 'node:http';
import { readFile, stat } from 'node:fs/promises';
import { extname, join, normalize, resolve } from 'node:path';

const root = resolve(process.argv[2] ?? 'dist');
const port = Number(process.argv[3] ?? 4300);
const types = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.json': 'application/json',
  '.svg': 'image/svg+xml', '.png': 'image/png', '.ico': 'image/x-icon', '.woff2': 'font/woff2', '.txt': 'text/plain' };
const api = /^\/(api|auth|oauth2|\.well-known|sync|q|openapi)(\/|$)/;

createServer(async (req, res) => {
  const path = decodeURIComponent(new URL(req.url ?? '/', 'http://x').pathname);
  if (api.test(path)) {
    res.writeHead(502, { 'content-type': 'text/plain' }).end('not mocked: ' + path);
    return;
  }
  let file = join(root, normalize(path));
  if (!file.startsWith(root)) {
    res.writeHead(400).end();
    return;
  }
  try {
    if (!(await stat(file)).isFile()) throw new Error('directory');
  } catch {
    file = join(root, 'index.html');
  }
  const body = await readFile(file);
  res.writeHead(200, { 'content-type': types[extname(file)] ?? 'application/octet-stream' }).end(body);
}).listen(port, () => console.log(`serving ${root} on http://localhost:${port}`));
