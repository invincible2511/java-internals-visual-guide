import path from 'node:path';
import { fileURLToPath } from 'node:url';

const docsRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../../docs');

/**
 * The chapters are written for GitHub: relative links to .md files and a leading H1.
 * On the site the H1 comes from the title, and links must point at page URLs.
 */
export function remarkGuide({ base }) {
	return (tree, file) => {
		const first = tree.children.findIndex((n) => n.type !== 'yaml' && n.type !== 'html');
		if (tree.children[first]?.type === 'heading' && tree.children[first].depth === 1) tree.children.splice(first, 1);
		walk(tree, alertToAside);
		if (!file.path) return;
		if (path.relative(docsRoot, file.path).replace(/\\/g, '/').toLowerCase() === 'index.md') tidyChapterList(tree);
		walk(tree, (node) => {
			if ((node.type === 'link' || node.type === 'definition') && typeof node.url === 'string') {
				node.url = pageUrl(node.url, file.path, base) ?? node.url;
			}
		});
	};
}

/**
 * On GitHub the home page lists chapters as "[Title](link): summary", or as a table.
 * On the site each chapter is a card, so tables become lists and the colon goes.
 */
function tidyChapterList(tree) {
	walk(tree, (node) => {
		for (const [i, child] of (node.children ?? []).entries()) {
			const [head, ...rows] = child.type === 'table' ? child.children : [];
			if (toText(head?.children[0]) !== '#') continue;
			node.children[i] = {
				type: 'list',
				ordered: true,
				spread: false,
				children: rows.map(({ children: [, title, summary] }) => ({
					type: 'listItem',
					spread: false,
					children: [{ type: 'paragraph', children: [...(title?.children ?? []), ...(summary ? [{ type: 'text', value: ': ' }, ...summary.children] : [])] }],
				})),
			};
		}
	});
	walk(tree, (node) => {
		if (node.type !== 'listItem') return;
		const [link, text] = node.children[0]?.children ?? [];
		if (link?.type === 'link' && text?.type === 'text') text.value = text.value.replace(/^:\s*/, '');
	});
}

function toText(node) {
	return node ? (node.value ?? (node.children ?? []).map(toText).join('')).trim() : '';
}

const alertTitles = { NOTE: 'Note', TIP: 'Tip', IMPORTANT: 'Important', WARNING: 'Caution', CAUTION: 'Danger' };
const alertKinds = { NOTE: 'note', TIP: 'tip', IMPORTANT: 'note', WARNING: 'caution', CAUTION: 'danger' };

/** GitHub alerts ("> [!NOTE]") render on GitHub; on the site they become Starlight asides. */
function alertToAside(node) {
	if (node.type !== 'blockquote') return;
	const first = node.children[0];
	const text = first?.type === 'paragraph' ? first.children[0] : undefined;
	const m = text?.type === 'text' ? /^\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)\]\s*/.exec(text.value) : null;
	if (!m) return;
	text.value = text.value.slice(m[0].length);
	if (!text.value) first.children.shift();
	if (!first.children.length) node.children.shift();
	// A first paragraph that is only bold text ("**In one minute**") becomes the title.
	let title = alertTitles[m[1]];
	const lead = node.children[0];
	if (lead?.type === 'paragraph' && lead.children.length === 1 && lead.children[0].type === 'strong') {
		title = toText(lead);
		node.children.shift();
	}
	const kind = alertKinds[m[1]];
	node.data = { hName: 'aside', hProperties: { className: ['starlight-aside', `starlight-aside--${kind}`], ariaLabel: title } };
	node.children = [
		{ type: 'paragraph', data: { hProperties: { className: ['starlight-aside__title'], ariaHidden: 'true' } }, children: [{ type: 'text', value: title }] },
		{ type: 'asideContent', data: { hName: 'div', hProperties: { className: ['starlight-aside__content'] } }, children: node.children },
	];
}

function pageUrl(url, from, base) {
	const m = /^([^:#?]+\.md)(#.*)?$/.exec(url);
	if (!m || url.startsWith('/')) return;
	const target = path.relative(docsRoot, path.resolve(path.dirname(from), m[1]));
	if (target.startsWith('..')) return;
	const slug = target.replace(/\\/g, '/').replace(/\.md$/, '').replace(/(^|\/)index$/, '');
	return `${base}/${slug ? `${slug}/` : ''}${m[2] ?? ''}`;
}

function walk(node, fn) {
	fn(node);
	for (const child of node.children ?? []) walk(child, fn);
}

/**
 * Mermaid scales a diagram down to fit, so a wide one ends up with unreadable text.
 * Stop shrinking at 70% of the natural size and let the figure scroll instead.
 */
export function rehypeDiagramSize() {
	return (tree) =>
		walk(tree, (node) => {
			if (node.tagName !== 'svg' || typeof node.properties?.style !== 'string') return;
			const width = Number(/max-width:\s*([\d.]+)px/.exec(node.properties.style)?.[1]);
			if (width > 400) node.properties.style += `;min-width:${Math.round(width * 0.7)}px`;
		});
}
