import { execFileSync } from 'node:child_process';
import { defineRouteMiddleware } from '@astrojs/starlight/route-data';
import guide from '../../guide.config.mjs';
import { author, origin } from './guides.mjs';

const site = `${origin}/${guide.repo}/`;
const person = { '@type': 'Person', name: author.name, url: author.url };

/** Adds the number to each chapter in the sidebar, the home page hero, social images and structured data. */
export const onRequest = defineRouteMiddleware((context) => {
	const route = context.locals.starlightRoute;
	const { entry, id, head } = route;
	numberChapters(route.sidebar);
	// Starlight reads dates only for files under src/content/docs; the chapters live in docs/.
	if (entry.filePath && !route.lastUpdated && id !== '') route.lastUpdated = lastCommit(entry.filePath);

	const url = new URL(context.url.pathname, origin).href;
	const image = `${site}og/${id || 'index'}.png`;
	head.push(
		{ tag: 'meta', attrs: { property: 'og:image', content: image } },
		{ tag: 'meta', attrs: { property: 'og:image:width', content: '1200' } },
		{ tag: 'meta', attrs: { property: 'og:image:height', content: '630' } },
		{ tag: 'meta', attrs: { name: 'twitter:image', content: image } },
	);

	if (id === '') {
		entry.data.template = 'splash';
		route.hasSidebar = false;
		route.toc = undefined;
		entry.data.hero = {
			title: guide.heroTitle,
			tagline: guide.tagline,
			actions: [
				{ text: 'Start with chapter 1', link: firstChapter(route.sidebar), icon: 'right-arrow', variant: 'primary' },
				{ text: 'Star on GitHub', link: `https://github.com/invincible2511/${guide.repo}`, icon: 'github', variant: 'minimal' },
			],
		};
		ld(head, [
			{ '@type': 'WebSite', name: guide.title, url: site, description: guide.description, inLanguage: 'en', author: person },
			{
				'@type': 'ItemList',
				name: `${guide.title} chapters`,
				itemListElement: chapters(route.sidebar).map((c, i) => ({ '@type': 'ListItem', position: i + 1, url: new URL(c.href, origin).href, name: c.title })),
			},
		]);
		return;
	}

	ld(head, [
		{
			'@type': 'TechArticle',
			headline: entry.data.title,
			description: entry.data.description,
			url,
			image,
			inLanguage: 'en',
			author: person,
			datePublished: firstCommit(entry.filePath),
			dateModified: route.lastUpdated?.toISOString(),
			about: { '@type': 'Thing', name: guide.topic, sameAs: guide.topicUrl },
			isPartOf: { '@type': 'WebSite', name: guide.title, url: site },
			isAccessibleForFree: true,
			license: 'https://creativecommons.org/licenses/by/4.0/',
		},
		{
			'@type': 'BreadcrumbList',
			itemListElement: [
				{ '@type': 'ListItem', position: 1, name: guide.title, item: site },
				{ '@type': 'ListItem', position: 2, name: entry.data.title, item: url },
			],
		},
	]);
});

function ld(head, graph) {
	head.push({ tag: 'script', attrs: { type: 'application/ld+json' }, content: JSON.stringify({ '@context': 'https://schema.org', '@graph': graph }).replace(/</g, '\\u003c') });
}

function chapters(sidebar) {
	const group = sidebar.find((e) => e.type === 'group' && e.label === 'Chapters');
	return (group?.entries ?? []).filter((e) => e.type === 'link').map((e) => ({ href: e.href, title: e.attrs['data-title'] ?? e.label }));
}

function firstChapter(sidebar) {
	return chapters(sidebar)[0]?.href ?? '#';
}

function numberChapters(sidebar) {
	const group = sidebar.find((e) => e.type === 'group' && e.label === 'Chapters');
	for (const e of group?.entries ?? []) {
		const n = /\/chapters\/(\d+)-/.exec(e.href ?? '')?.[1];
		if (!n || e.attrs['data-title']) continue;
		e.attrs['data-title'] = e.label;
		// The sidebar shows the short title, the part before any colon.
		e.label = `${Number(n)}. ${e.label.split(': ')[0]}`;
	}
}

const dates = new Map();
function git(args) {
	const key = args.join(' ');
	if (!dates.has(key)) {
		let out;
		try {
			out = execFileSync('git', args, { encoding: 'utf8' }).trim().split('\n').pop() || undefined;
		} catch {}
		dates.set(key, out);
	}
	return dates.get(key);
}
function firstCommit(file) {
	return file ? git(['log', '--diff-filter=A', '--follow', '--format=%cI', '--', file]) : undefined;
}
function lastCommit(file) {
	const date = git(['log', '-1', '--format=%cI', '--', file]);
	return date ? new Date(date) : undefined;
}
