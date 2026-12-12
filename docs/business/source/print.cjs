// Prints the business documents in this folder to the PDFs one folder up. From the repository root, after
// `npm install` in frontend/ (it uses the Playwright there, and loads two fonts from Google Fonts):
//   node docs/business/source/print.cjs
const path = require('node:path');
const { chromium } = require(path.join(__dirname, '../../../frontend/node_modules/@playwright/test'));

(async () => {
  const browser = await chromium.launch();
  for (const name of ['directory-executive-summary', 'member-and-agent-onboarding']) {
    const page = await browser.newPage({ viewport: { width: 1200, height: 900 }, colorScheme: 'light' });
    await page.goto(`file://${path.join(__dirname, name + '.html')}`, { waitUntil: 'networkidle' });
    // Pictures load as they scroll into view; a printed page has no scrolling.
    await page.evaluate(() => Promise.all([document.fonts.ready,
      ...[...document.images].map((i) => { i.loading = 'eager'; return i.decode(); })]));
    await page.pdf({
      path: path.join(__dirname, '..', name + '.pdf'), format: 'Letter', printBackground: true, scale: 0.72,
      margin: { top: '0.45in', bottom: '0.5in', left: '0.45in', right: '0.45in' },
      displayHeaderFooter: true, headerTemplate: '<span></span>',
      footerTemplate: '<div style="font:9px Inter,sans-serif;color:#777;width:100%;text-align:center">'
        + '<span class="pageNumber"></span>/<span class="totalPages"></span></div>',
    });
  }
  await browser.close();
})();
