# Canonical cognitive serialization v1

**Status:** isolated implementation in `cognitive-memory-audit-v1`; not connected to the legacy vault.

## Boundary decision

The domain remains independent of Android, Room, SQLite and AI providers. This first implementation makes an explicit trade-off: Kotlinx Serialization annotations are applied to the cognitive value types, with custom serializers for `CognitiveId` and `Instant`. This avoids duplicating every domain model as a persistence DTO while keeping the dependency JVM-only and platform-neutral. The choice is explicit and can be replaced by external DTOs if the domain later needs to be serialization-library-free.

## Canonical format

Each record is an envelope containing:

- `formatVersion`: envelope format version (currently 1);
- `objectType`: stable caller-supplied type discriminator;
- `schemaVersion`: supported cognitive schema version (currently 1);
- `payload`: complete serialized object;
- `sha256`: lowercase SHA-256 of the canonical envelope without the fingerprint field.

JSON object keys are recursively sorted before hashing and emission. Unordered set-valued fields are sorted by their canonical JSON representation; lists retain their declared order. Defaults and explicit nulls are emitted. Unknown envelope and payload fields are rejected. The decoder rejects unsupported envelope or object schema versions instead of coercing them.

## Critical scalar representations

- `CognitiveId` is a canonical UUID string.
- `Instant` is canonical `Instant.toString()` UTC text and must parse back to the same representation; nanoseconds are retained.
- Non-finite floating-point values are rejected by the JSON configuration and by the domain constructors.

## Acceptance coverage

The test suite round-trips every cognitive value type, including nested value objects, and checks deterministic output, map/set ordering, null/default emission, future/invalid versions, unknown fields, malformed JSON, invariant violations, non-finite floating-point values, strict timestamps, UUID strings and fingerprint tampering.

## Integrity and limitations

The fingerprint detects accidental or malicious modification only when the expected digest is trusted. It is not a digital signature, does not authenticate an author, and does not provide encryption or access control. Those concerns belong to a future storage/security adapter.

The codec is deliberately not a database, transaction manager, migration runner, backup system or projection writer. It performs no background work and does not read or modify the existing memory vault.

## Compatibility policy

Version 1 accepts only schema version 1. A future schema requires a separately reviewed decoder/migration path. No unknown field is silently ignored. Any migration must preserve the original bytes and fingerprint until the migrated record has been verified and a restoration path tested.
