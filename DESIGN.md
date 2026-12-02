# LedgerPulse design system

**Graphite workbench** pairs a graphite transaction canvas with an oyster evidence inspector. Warm copper follows the selected evidence from the second capture on the landing page into the studio's graph, replay and citations. The warm public page and the dark canvas share the same tokens, typography and control geometry.

## Direction study

| Direction | Page and workspace posture | Design read |
| --- | --- | --- |
| Editorial docket | Ivory and cobalt, serif headline, document-first evidence columns | Strong case review and public hierarchy. Making the document the default workspace would give the transaction graph less room. |
| **Graphite workbench** | Graphite canvas, oyster evidence sheet, copper selection, branching paths over a chronological strip | Makes one evidence selection legible across three surfaces. The paper inspector gives detailed review a distinct surface while keeping the graph central. |
| Transaction debugger | Chalk and oxide orange, tabular timestamps, event-first tracing | Strong sequence scanning and provenance. The command-line density would increase the reading burden for occasional analysts and reviewers. |

Reviewed local concept boards use synthetic illustrative content. [Direction comparison](docs/design/direction-study.png) · [Landing concept](docs/design/landing-concept.png) · [Studio concept](docs/design/studio-concept.png)

## Tokens

| Role | Value |
| --- | --- |
| Public ground, evidence sheet, raised paper | `#F3EFE6`, `#F3EFE6`, `#FCF9F2` |
| Canvas, raised graphite | `#20252C`, `#293039` |
| Paper ink and secondary, graphite ink and secondary | `#20242A` / `#545B65`, `#F4F0E8` / `#BCBFC3` |
| Paper rules and control boundary | `#D5CDC0`, `#827467` |
| Graphite rules and control boundary | `#383E46`, `#8794A2` |
| Paper action, graphite selection and selected fill | `#913C24`, `#FFB486`, `#44342F` |
| Paper danger, graphite danger | `#9A3442`, `#FFA8B2` |
| Focus on paper and graphite | `#126769`, `#82DFDA` |

In implementation, centralize colors and fonts in root tokens and surface aliases. The local contrast check measured 13.58:1 for main text on paper, 13.56:1 on graphite, and 6.36:1 and 8.90:1 for the copper text pairs. Use stronger boundary tokens for interactive controls. Shape, border and text carry selection or status alongside hue. Confirm contrast and focus with rendered components in Phase 3B.

- **Type** uses Spectral for large landing and selected-evidence headings, Instrument Sans for controls and readable prose, and IBM Plex Mono for amounts, identifiers and time. Fonts in the concept boards are local stand-ins. Plan local font files with system fallbacks. Reserve mono for values and identifiers. Standardize tabular numerals and paired currency codes.
- **Scale** uses 4, 8, 12, 16, 24, 32, 48 and 64 px spacing, 1 px dividers, 4 px controls and 6 px panels. Use 14–16 px body/UI type in the studio, 18–32 px case headings and a public display range of 48–84 px. Keep the landing container centered and capped at 1,300 px. Use plain fills, one border hierarchy and an overlay shadow only where necessary.
- **Components** include a text-first case row, provenance label, typed transaction node, evidence key/value row, event rail, citation button, monetary comparison row and versioned approval row. Use sentence-case labels, visible focus outlines, and 44 px interactive targets where practical. Existing Lucide icons can clarify actions with accessible names.
- **Amounts** align by currency and decimal position. Show unavailable values as “Unknown” or “Unavailable” with the reason. Keep historical, hypothetical and verified values visibly labeled. Use explicit timestamps and time zones. A signed change and a text label convey impact.

## Landmark layouts

**Landing.** Wordmark, a brief “How it works” anchor, sign-in and isolated demo entry. “Trace what went wrong.” opens a wide synthetic replay with three selectable scenarios. The preview starts as a readable still and plays only when requested. Evidence nodes and the event rail share focus. Projected reversals and the administrative waiver have distinct labels. The scenario entry carries the chosen example to Scenario Lab. Keep the primary action visible at 1,280 × 800.

**Investigation studio.** Top navigation for Cases, Scenario Lab and Operations. On wide screens, allocate roughly 224–256 px to the inbox, the flexible middle to the canvas and replay, and 300–340 px to the inspector. Case context stays above the canvas. AI, resolution and activity use case tabs and keep the evidence selection when switching. On tablet, collapse the inbox and make the inspector an inline panel or closable drawer. On phones, use a single-column case page with evidence list and replay first, accessible graph on demand, and vertical before/after comparisons. Keep approval and execution controls visible as labeled actions with separate confirmations.

## Motion and interaction

- Use Motion for 120–180 ms opacity/transform transitions on panel changes and a 180–240 ms highlight on the active edge path. Animate only the selected path. Keep context and other node positions steady during replay.
- A single selected evidence key drives canvas highlight, inspector and timeline emphasis. “Next event” advances in server order. During playback, future nodes can remain as subdued graph context while the replay numbers come from the active event. Unknown-time rows stay reachable in a separate group and remain outside timed playback.
- Show before/after figures side by side with an explicit delta. Use a single highlight when proposal state changes after the server confirms it. Separate approval from execution. Restore focus to the originating control or updated heading after a drawer closes or a decision completes.
- Honor reduced motion with a static landing preview, immediate panel and selection changes, and manual event stepping. Provide pause, previous/next controls, a focus-visible event list, keyboard-operable graph nodes and equivalent list access. Announce selection and completed actions through a small polite live region. Preserve readable content with motion and scripting disabled on the public page.
- Keep inner scrolling predictable and keyboard accessible. Shrink grid tracks with `minmax(0, 1fr)` and clip incidental horizontal overflow at the document. Retain a separately scrollable table region when full-width records require it. Run the Hallmark render and keyboard/reduced-motion review against real Phase 3B output. [React Flow accessibility](https://reactflow.dev/learn/advanced-use/accessibility) · [Motion reduced motion](https://motion.dev/docs/react-use-reduced-motion)
