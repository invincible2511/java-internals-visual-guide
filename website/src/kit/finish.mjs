/** Runs after astro build: keeps the old sitemap.xml address and checks every internal link and #anchor. */
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import guide from '../../guide.config.mjs';

const dist = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../dist');
const base = `/${guide.repo}/`;

// MkDocs published sitemap.xml, and search engines were given that address.
if (fs.existsSync(path.join(dist, 'sitemap-1.xml'))) throw new Error('The sitemap has more than one part; sitemap.xml would miss pages');
fs.copyFileSync(path.join(dist, 'sitemap-0.xml'), path.join(dist, 'sitemap.xml'));

const pages = new Map();
(function scan(dir) {
	for (const f of fs.readdirSync(dir, { withFileTypes: true })) {
		const full = path.join(dir, f.name);
		if (f.isDirectory()) scan(full);
		else if (f.name.endsWith('.html')) pages.set(full, fs.readFileSync(full, 'utf8'));
	}
})(dist);

const ids = new Map();
const idsOf = (file) => {
	if (!ids.has(file)) ids.set(file, new Set([...pages.get(file).matchAll(/\sid="([^"]+)"/g)].map((m) => m[1])));
	return ids.get(file);
};

const broken = [];
for (const [file, html] of pages) {
	if (file.endsWith('404.html')) continue;
	const here = '/' + path.relative(dist, path.dirname(file)).replace(/\\/g, '/');
	for (const [, raw] of html.matchAll(/\shref="([^"]+)"/g)) {
		const href = raw.replace(/&amp;/g, '&');
		if (/^(https?:|mailto:|data:)/.test(href)) continue;
		const [p, hash] = href.split('#');
		let target = file;
		if (p) {
			if (!p.startsWith(base)) {
				if (p.startsWith('/')) broken.push(`${here}: ${href} (outside the site)`);
				continue;
			}
			const rel = decodeURIComponent(p.slice(base.length));
			const candidates = [path.join(dist, rel), path.join(dist, rel, 'index.html')];
			target = candidates.find((c) => fs.existsSync(c) && fs.statSync(c).isFile());
			if (!target) { broken.push(`${here}: ${href}`); continue; }
		}
		if (hash && target.endsWith('.html') && !idsOf(target).has(decodeURIComponent(hash))) broken.push(`${here}: ${href} (no such anchor)`);
	}
}
if (broken.length) {
	console.error(`finish: ${broken.length} broken link(s):\n  ${[...new Set(broken)].join('\n  ')}`);
	process.exit(1);
}
console.log(`finish: ${pages.size} pages, all internal links and anchors resolve`);
