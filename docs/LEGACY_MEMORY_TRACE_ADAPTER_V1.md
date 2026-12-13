# Legacy MemoryTrace Read Adapter — V1

## Scope and safety boundary

`LegacyMemoryTraceMapper` is a deterministic, pure Kotlin/JVM read projection in
`:cognition-core`. It accepts a platform-independent `LegacyMemoryTraceInput`
whose fields mirror the historical `MemoryTrace` row shape in
`CognitiveMemoryVault.kt`.

The mapper does not open SQLite, access Android APIs, read or write the journal,
load or rebuild embeddings, modify the legacy row, or write to the canonical
store. It is suitable for comparative double reads only. It does not activate a
migration, dual-write path, or production storage adapter.

## Projection rules

| Legacy field | Candidate projection | Qualification |
|---|---|---|
| `traceId` | Deterministic `CognitiveId` for the claim and temporal subject | Original value retained as `legacyTraceId`; never replaced |
| `rowId` | Migration metadata | Retained as the original row identifier |
| `contenu` | `CognitiveClaim.statement` | Blank content yields no claim rather than invented text |
| `domaine` | `CognitiveClaim.domain` | Blank domain uses an explicit sentinel and warning |
| `sourceRef` | Optional `CognitiveSource(kind = UNKNOWN)` | Nonblank reference remains unverified; blank means unknown source |
| `entites` | Entity concept candidates | Delimiter parsing is a convenience projection; raw field remains unstructured |
| `motsCles` | Keyword concept candidates | Same limitation; tokens are not asserted as validated ontology terms |
| `liensAssoc` | Raw migration metadata | Never promoted to typed graph relations |
| `statut`, `valence` | Raw migration metadata | Never translated into truth, confidence, corroboration, authority, or approval |
| `createdAt` | `recordedAt` | Parsed using the caller-injected `ZoneId`; not occurrence, acquisition, or verification time |

Every nonblank legacy content row is represented as an `HYPOTHESIS` candidate
with no evidence links. It is never promoted to `CORROBORATED` by legacy status
or valence. A source reference is not evidence and its authority is unknown.

## Deterministic identity

Identifiers are derived from a fixed mapper namespace, a record-kind discriminator,
and the original `traceId` (plus concept field and normalized token for concept
candidates). SHA-256 is truncated to 128 bits and UUID version/variant bits are
set to produce canonical UUID-shaped values. This is a deterministic project
scheme, not a claim of RFC 4122 SHA-1 UUIDv5 compatibility.

Repeated reads of the same trace under the same mapper version produce identical
claim, source, temporal-subject, and concept identifiers. The mapper version is
part of the namespace so a future identity policy can be versioned explicitly.

## Temporal interpretation

The historical format is strictly `uuuu-MM-dd HH:mm`. The caller must inject
the applicable `ZoneId`. A timestamp that is invalid, falls into a daylight
saving gap, or is ambiguous during a daylight saving overlap is rejected rather
than silently shifted or assigned an arbitrary offset.

A temporal record is created only when a claim exists. If legacy content is
blank, `claim` and `temporal` are both null; a source reference by itself does
not create an orphan temporal subject.

Only `recordedAt` is populated. `occurredAt`, `acquiredAt`, and
`lastVerifiedAt` remain null because the old row format does not distinguish
those events.

## Verification boundary

Tests use synthetic rows matching the real legacy field layout. They verify
stable IDs, original ID preservation, unknown/unverified provenance, no
promotion of old status/valence, strict local-time conversion, unstructured
concept projection, and blank/malformed field behavior.

This adapter is a read-only candidate projection, not evidence that the old
database, journal, or embeddings are mutually consistent. Comparative counts,
content checks, relationships, search behavior, and fingerprints remain a
separate migration-validation step under §10.


## Comparative double-read — §10.4

`LegacyVaultComparativeEvaluator` accepts a supplied immutable list of
`LegacyMemoryTraceInput` rows and returns a deterministic
`LegacyComparativeAuditReport`. It performs no database access and does not
write to the canonical store or mutate the supplied rows.

Before mapping, rows are grouped by their original `traceId`:

- **Exact duplicate:** rows whose content and legacy metadata are identical
  (the SQLite `rowId` is treated only as storage identity) are represented
  once. Additional rows are quarantined as `EXACT_DUPLICATE`.
- **Divergent collision:** if a shared `traceId` has differing content or
  metadata, every row in that group is quarantined as
  `DIVERGENT_ID_COLLISION`. No winner is selected based on list order.

The report compares total rows read, candidate claims projected, quarantined
rows, unknown versus unverified source references, and extracted concept
candidates. Every projected claim, source, temporal record and concept is
encoded and decoded through its canonical codec. The report retains the
canonical SHA-256 fingerprint and verifies that the identifier and relevant
legacy content/locator/label survive the round trip. A failed invariant or
canonical round trip quarantines the row as `CORRUPT_ENCODING`.

Rows with blank content are counted as read but do not produce claims or
temporal records; they are quarantined as `EMPTY_CONTENT`. Invalid or
DST-ambiguous timestamps are quarantined as `INVALID_TIMESTAMP`. The
evaluator is deterministic for the same input order and values; it does not
infer chronology or authority from the order of rows.

## Quarantine and cleanup policy — §10.5

`QuarantinedLegacyRecord` preserves the original `traceId`, row identifier,
anomaly category and a technical diagnostic. The supported categories are:

| Category | Default disposition | Rationale |
|---|---|---|
| `EMPTY_CONTENT` | `RETAIN_FOR_DIAGNOSTIC` | Empty content may still have recoverable metadata |
| `INVALID_TIMESTAMP` | `RETAIN_FOR_DIAGNOSTIC` | Could indicate malformed input, timezone ambiguity or storage damage |
| `EXACT_DUPLICATE` | `RETAIN_FOR_DIAGNOSTIC` | A duplicate is not disposable until canonical consolidation is confirmed |
| `DIVERGENT_ID_COLLISION` | `REQUIRES_HUMAN_REVIEW` | Conflicting rows must never be resolved by arbitrary selection |
| `CORRUPT_ENCODING` | `RETAIN_FOR_DIAGNOSTIC` | Preserve evidence useful for diagnosing serialization or storage faults |

The policy can return `ELIGIBLE_FOR_PURGE_WITH_AUDIT` only when all required
conditions are explicitly supplied:

- For an exact duplicate: canonical consolidation of the retained record has
  been confirmed.
- For an empty record: no recoverable metadata remains.
- In both cases: an authorized erasure decision exists and an anonymous audit
  record has already been recorded.

This disposition means **eligible**, not deleted. The quarantine component has
no purge operation, performs no automatic cleanup and cannot authorize erasure.
Actual deletion remains a separate, authenticated operation subject to the
canonical store's erasure contract. Divergent collisions always require human
review. Invalid timestamps and corrupt encodings remain retained for diagnosis,
including investigation of possible storage-media wear or corruption.

The test suite uses synthetic records with normal content, empty content,
identical duplicate rows, divergent `traceId` collisions, special Unicode and
punctuation, malformed timestamps and daylight-saving transitions. It checks
counts, deterministic reports, canonical SHA-256 round trips, identity/content
preservation, and the explicit authorization gates for purge eligibility.
