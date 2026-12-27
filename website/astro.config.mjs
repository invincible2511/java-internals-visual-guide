import { unified } from '@astrojs/markdown-remark';
import starlight from '@astrojs/starlight';
import rehypeMermaid from '@beoe/rehype-mermaid';
import { defineConfig } from 'astro/config';
import guide from './guide.config.mjs';
import { origin } from './src/kit/guides.mjs';
import { rehypeDiagramSize, remarkGuide } from './src/kit/markdown.mjs';
import fs from 'node:fs';

const base = `/${guide.repo}`;
const chapters = fs
	.readdirSync(new URL('../docs/chapters/', import.meta.url))
	.filter((f) => f.endsWith('.md'))
	.sort()
	.map((f) => `chapters/${f.slice(0, -3)}`);
const repoUrl = `https://github.com/invincible2511/${guide.repo}`;

export default defineConfig({
	site: origin,
	base,
	trailingSlash: 'always',
	prefetch: { prefetchAll: true, defaultStrategy: 'hover' },
	markdown: {
		processor: unified({
			// Keep -- and quotes as typed; they are often part of code.
			smartypants: false,
			remarkPlugins: [[remarkGuide, { base }]],
			rehypePlugins: [[rehypeMermaid, { strategy: 'inline', darkScheme: 'class', mermaidConfig: { theme: 'neutral' } }], rehypeDiagramSize],
		}),
	},
	integrations: [
		starlight({
			title: guide.title,
			description: guide.description,
			favicon: '/favicon.svg',
			logo: { light: './src/kit/generated/logo-light.svg', dark: './src/kit/generated/logo-dark.svg', alt: '' },
						editLink: { baseUrl: `${repoUrl}/edit/main/website/` },
			lastUpdated: true,
			customCss: ['./src/kit/generated/accent.css', './src/kit/guide.css'],
			routeMiddleware: './src/kit/route.mjs',
			components: {
				Footer: './src/kit/Footer.astro',
				Header: './src/kit/Header.astro',
				PageTitle: './src/kit/PageTitle.astro',
				SocialIcons: './src/kit/SocialIcons.astro',
			},
			sidebar: [
				...guide.sidebarExtra,
				// Listed from the folder: Starlight's autogenerate only sees files under src/content/docs.
				{ label: 'Chapters', items: chapters },
			],
			expressiveCode: {
				themes: ['github-dark-default', 'github-light-default'],
				styleOverrides: { borderRadius: '0.5rem' },
			},
			head: [
				// Restore a hidden chapter list before the first paint, so the page does not jump.
				{ tag: 'script', content: "try { if (localStorage.getItem('page-list') === 'hidden') document.documentElement.setAttribute('data-list-hidden', ''); } catch {}" },
				{ tag: 'meta', attrs: { name: 'author', content: 'Ajinkya Ashokrao Pawar' } },
			],
		}),
	],
});
