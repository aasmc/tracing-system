---
name: tcs-knowledge-base
description: Builds and maintains the TCS v2 knowledge base — a single self-contained HTML page with one section per module, explaining how the code works with dynamic data-flow and database visualizations. Use when creating or updating the knowledge base after a phase, or when the user asks how a module works.
---

# TCS Knowledge Base

The knowledge base is a single self-contained HTML page: `docs/knowledge-base/index.html` in the repository root (`/Users/aasmc/Desktop/tracing-system`). It exists so that the user and future readers understand how the system works without reading every source file.

## Hard requirements

- **One file.** All CSS and JS inline; no external dependencies, no CDN, no build step. Must work opened from the filesystem (`file://`).
- **Language: Russian.** Technical terms may stay English where that is clearer (span, trace, partition, advisory lock).
- **One top-level section per module** of the `tcs-v2` reactor: starter (`otlp-kafka-export-tracing-starter`), `tc-domain`, `tc-persistence`, `tc-ingester`, `tc-query-api`, `tc-schema-changelog` + `tc-schema-migrator` (one shared section), `tc-test-infra`. A section appears only when the module has real code; skeleton modules get a one-line placeholder.
- **Subsections per module:** «Назначение» (what it is for, 2–4 sentences), «Как устроен» (key classes and their roles, with `file:line`-style path references as plain text), «Потоки данных» (dynamic visualization), «Работа с БД» (where applicable: what each repository does and *why*, with the query mechanics summarized from the adapter Javadoc).
- **Dynamic visualizations.** Data flows are animated (CSS animations or requestAnimationFrame JS): show a record/request travelling through the real components — e.g. Kafka record → decoder → batch builder → cache check → writer → partition; HTTP request → service → repository → SQL → partitioned tables. Animation must reflect the *actual* code paths read from the sources, not an idealized picture. Interactive controls (play/pause, step) are welcome; heavy frameworks are not.
- **Truthfulness.** Every statement must come from reading the actual code. Never invent behaviour. Where the code and a design doc disagree, the code wins.
- **Self-containment.** No references to design-doc section numbers or plan items in the page text (readers of the page may not have the docs).

## Update protocol

- The page is updated after every accepted phase and after any user-visible behavioural change, by the dedicated knowledge-base subagent.
- When updating, re-read the changed module's code (git log/diff since the last KB update helps) and update only the affected sections; keep the rest byte-identical where possible.
- The page footer carries the date of the last update and the git commit it reflects.

## Style

- Clean technical documentation look: system fonts, light theme, a fixed table of contents on the left, sections anchored.
- Diagrams are inline SVG animated with CSS/JS; no raster images, no canvas-heavy scenes that obscure the flows.
- Code identifiers in `<code>`; short code/SQL excerpts allowed in `<pre>` blocks (max ~15 lines each).
