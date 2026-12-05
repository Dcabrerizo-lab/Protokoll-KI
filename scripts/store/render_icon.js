// Rendert scripts/store/icon.svg als PNG ohne Transparenz: node render_icon.js <Größe> <Ziel.png>
const { chromium } = require('playwright');
const fs = require('fs');
const path = require('path');
(async () => {
  const [size, out] = [parseInt(process.argv[2], 10), process.argv[3]];
  const svg = fs.readFileSync(path.join(__dirname, 'icon.svg'), 'utf8').replace(/width="1024" height="1024"/, `width="${size}" height="${size}"`);
  const b = await chromium.launch();
  const p = await b.newPage({ viewport: { width: size, height: size }, deviceScaleFactor: 1 });
  await p.setContent(`<html><body style="margin:0;background:#4F46E5">${svg}</body></html>`);
  await p.screenshot({ path: out, omitBackground: false, clip: { x: 0, y: 0, width: size, height: size } });
  await b.close();
})();
