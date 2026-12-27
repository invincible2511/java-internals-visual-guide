/** Writes the files that follow from guide.config.mjs: accent CSS, logos, favicon and one social image per page. */
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { chromium } from 'playwright';
import guide from '../../guide.config.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const docs = path.resolve(root, '../docs');
const gen = path.join(root, 'src/kit/generated');
const og = path.join(root, 'public/og');
fs.mkdirSync(gen, { recursive: true });
fs.mkdirSync(og, { recursive: true });

const { dark, light } = guide.accent;
fs.writeFileSync(
	path.join(gen, 'accent.css'),
	`:root{--sl-color-accent-low:${dark.low};--sl-color-accent:${dark.mid};--sl-color-accent-high:${dark.high}}\n` +
		`:root[data-theme='light']{--sl-color-accent-low:${light.low};--sl-color-accent:${light.mid};--sl-color-accent-high:${light.high}}\n`,
);
// Two nodes and one edge: a diagram reduced to its smallest form.
const mark = (color) =>
	`<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 32 32" fill="none"><path d="M9 9H23V23" stroke="${color}" stroke-width="3" stroke-linecap="round" stroke-linejoin="round"/><circle cx="9" cy="9" r="5" fill="${color}"/><circle cx="23" cy="23" r="5" fill="${color}"/></svg>\n`;
fs.writeFileSync(path.join(gen, 'logo-dark.svg'), mark(dark.mid));
fs.writeFileSync(path.join(gen, 'logo-light.svg'), mark(light.mid));
fs.writeFileSync(path.join(root, 'public/favicon.svg'), mark(light.mid));

const mascot = `data:image/svg+xml;base64,${fs.readFileSync(path.join(root, 'public/mascot.svg')).toString('base64')}`;

const pages = [];
(function scan(dir) {
	for (const f of fs.readdirSync(dir, { withFileTypes: true })) {
		const full = path.join(dir, f.name);
		if (f.isDirectory()) scan(full);
		else if (f.name.endsWith('.md')) pages.push(full);
	}
})(docs);

const esc = (s) => s.replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' })[c]);
const browser = await chromium.launch();
const page = await browser.newPage({ viewport: { width: 1200, height: 630 } });
let made = 0;
for (const file of pages) {
	const id = path.relative(docs, file).replace(/\\/g, '/').replace(/\.md$/, '');
	const out = path.join(og, `${id}.png`);
	if (fs.existsSync(out) && fs.statSync(out).mtimeMs > Math.max(fs.statSync(file).mtimeMs, fs.statSync(fileURLToPath(import.meta.url)).mtimeMs)) continue;
	const fm = /^---\n([\s\S]*?)\n---/.exec(fs.readFileSync(file, 'utf8').replace(/\r\n/g, '\n'))?.[1] ?? '';
	const field = (k) => (new RegExp(`^${k}:\\s*(.+)$`, 'm').exec(fm)?.[1] ?? '').replace(/^['"]|['"]$/g, '');
	const num = /chapters\/(\d+)-/.exec(id)?.[1];
	const title = id === 'index' ? guide.title : field('title');
	const kicker = num ? `Chapter ${Number(num)}` : 'Free visual guide';
	await page.setContent(`<!doctype html><html><body style="margin:0">
<div style="width:1200px;height:630px;box-sizing:border-box;padding:72px 80px;background:#0f1216;color:#e8edf2;font-family:Inter,'Segoe UI',system-ui,sans-serif;display:flex;flex-direction:column;border-top:14px solid ${dark.mid}">
<div style="display:flex;align-items:center;gap:18px;font-size:30px;color:#aab4bf">${mark(dark.mid).replace('<svg ', '<svg width="44" height="44" ')}<span>${esc(guide.title)}</span></div>
<img src="${mascot}" style="position:absolute;top:62px;right:80px;height:150px">
<div style="margin-top:auto;font-size:28px;font-weight:600;letter-spacing:.02em;color:${dark.high}">${kicker}</div>
<div style="margin-top:14px;font-size:${title.length > 80 ? 46 : title.length > 40 ? 62 : 76}px;font-weight:700;line-height:1.08;letter-spacing:-.01em">${esc(title)}</div>
<div style="margin-top:auto;font-size:24px;color:#8a96a3">invincible2511.github.io/${guide.repo}</div>
</div></body></html>`);
	fs.mkdirSync(path.dirname(out), { recursive: true });
	await page.screenshot({ path: out });
	made++;
}
await browser.close();
console.log(`prepare: ${made} social image(s) written, ${pages.length - made} up to date`);
