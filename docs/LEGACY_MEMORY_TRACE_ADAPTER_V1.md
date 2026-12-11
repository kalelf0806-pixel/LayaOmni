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
