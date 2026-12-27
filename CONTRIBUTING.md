# Contributing

Corrections are the most valuable contribution. If a sentence is wrong, outdated, or true only for some JVMs or versions, please open an issue or a pull request.

## What makes a good change

- **Accuracy first.** Back non-trivial claims with an authoritative source: the JLS, the JVM specification, a JEP, JDK API documentation, an Oracle or OpenJDK guide, or the OpenJDK source. Add it to the chapter's References section.
- **Say when something is simplified.** A simple model that is labelled as simplified is better than an exhaustive one nobody reads, and much better than a simple one presented as the full truth.
- **Show, do not assert.** If a claim can be demonstrated with a short program, prefer that. Report what the program actually printed, and say when results vary between runs.
- **Original writing.** Do not paste text from blogs, books or other repositories.
- **Plain tone.** No marketing language, no emoji.

## Examples

- One single-file Java 21 program per idea, standard library only, in `examples/NN-topic/`.
- Each file starts with a comment that says what it shows and how to run it, including any JVM flags.
- It must compile with `javac --release 21 -Xlint:all -Werror` and finish on its own within a couple of minutes, even when it demonstrates a race or a deadlock (use daemon threads and timeouts).
- Register it, with its flags, in `scripts/run-examples.sh`.

Check everything before opening a pull request:

```bash
./scripts/run-examples.sh
(cd website && npm ci && npm run build)
```

## Chapters

Chapters live in `docs/chapters/` and are the single source for both GitHub and the documentation site. Each has front matter with a `title` and a `description` (under 160 characters), right after the H1 an "In one minute" box (`> [!TIP]`, then `> **In one minute**`, then 3 or 4 plain-language bullets with the core idea and why it matters), and the sections used throughout: explanation, at least one Mermaid diagram, the example and its output, Common misconceptions, Check yourself, References. Link to other chapters with relative `.md` links and to examples with full GitHub URLs, so the links work on GitHub and on the site. A new chapter needs no site configuration: the sidebar, numbering, social image and structured data come from the file name and front matter.

## Licensing

By contributing you agree that text contributions are licensed under CC BY 4.0 (see `LICENSE-TEXT`) and code contributions under the MIT License (see `LICENSE-CODE`).
