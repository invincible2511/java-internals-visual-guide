/** Everything that differs between the three guides. The rest of website/ is the same in each repo. */
export default {
	repo: 'java-internals-visual-guide',
	title: 'Java Internals Visual Guide',
	description:
		'How Java and the JVM work, explained with diagrams and runnable Java 21 examples: bytecode and JIT, memory, garbage collection, the memory model, locks, virtual threads and more.',
	heroTitle: 'Java internals explained visually',
	tagline: 'How the JVM really runs your code, one mechanism per chapter, with diagrams and small Java 21 programs you can run.',
	topic: 'Java (programming language)',
	topicUrl: 'https://dev.java/',
	// Starlight accent scales. dark: low is a tinted background, high is text on dark. light: the reverse.
	accent: {
		dark: { low: '#3d2410', mid: '#f0883e', high: '#ffd8b5' },
		light: { low: '#fdebd9', mid: '#b4530f', high: '#6b2f05' },
	},
	sidebarExtra: [{ label: 'Start here', items: ['how-to-read', 'running-examples'] }],
	// Shown in the home page hero and on social images. File: public/mascot.svg.
	mascot: {
		alt: 'Duke, the Java mascot',
		credit:
			'Duke, the Java mascot, comes from the <a href="https://openjdk.org/projects/duke/">OpenJDK Duke project</a> (BSD license), with a light outline added. Not affiliated with Oracle.',
	},
};
