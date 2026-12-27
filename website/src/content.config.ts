import { docsSchema } from '@astrojs/starlight/schema';
import { glob } from 'astro/loaders';
import { defineCollection } from 'astro:content';

// The chapters stay in docs/ so they read the same on GitHub and on the site.
export const collections = {
	docs: defineCollection({ loader: glob({ pattern: '**/*.md', base: '../docs' }), schema: docsSchema() }),
};
