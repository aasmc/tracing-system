# Phase 7-0 execution record (2026-12-04)

## Compatible source revisions

- Root: `8111b93cab4e7bcc99a1c71a05962a5c5502b0d9` — `Add the verified three-service Docker Compose demo`
- Nested `opentelemetry-demo`: `62332b809729d8731dd8bdc41658a2df7309fe07` — `Build the three-service tracing demo with live browser verification`

The final live runs used source-tree provenance before these commits. The exercised runtime code is unchanged by subsequent reports/state/README/KB-only documentation updates.

## Final accepted live evidence

Directory: `/tmp/tcs-live-phase7-complete/run{1,2,3}/`.

| Run | Evidence SHA-256 | `run.json` SHA-256 | Fingerprint union | Result |
|---|---|---|---:|---|
| 1 | `8f38624406c3b3b067afffbc3f4471d8a078808756a852b7b26ab620544c91db` | `e9136142db1a460bcc6875a1a289287d9bf8b4296b6b8c06bdf44bb60f61e983` | 769 | PASS L-08…L-12 |
| 2 | `c0b2e40ebe2cea7d7cfa84e3566c6744238dad95c38500d64c0d90784c0ded0f` | `67ead030ac88f98e19603e34754778330415898acb9020bf1deed2461d87e814` | 771 | PASS L-08…L-12 |
| 3 | `7de9ef6558afc11b68f4df0237de70cb04c34f7d49bb9ec6294109550981a357` | `2db80d4cb502bff6381ba5ffb6c50cd5d28375d4f99ad374df2eecdde906fffc` | 769 | PASS L-08…L-12 |

Every run: 300/300 operations, real Keycloak/Chromium, real DLQ continuation, PostgreSQL recovery without duplicate identities, zero secret matches, healthy services/zero restarts, cleanup of Compose containers/volumes/networks. Independent final review **APPROVE**, acceptance **ACCEPT** (`7-final-review.md`, `7-acceptance.md`).

Root README records the nested SHA and the compatible-checkout workflow. This record carries the root SHA that cannot be embedded in its own commit.
