# Universal Hardware and Durable Storage Adapters — V1

## Scope and separation

This tranche adds platform-neutral JVM adapters around the already defined cognitive and safety contracts. It does not connect them to the historical `CognitiveMemoryVault`, Room, or the application's live memory flow. No migration, backfill, dual-write, automatic promotion, or merge is performed.

`cognition-core` and `safety-core` remain Kotlin/JVM 17 modules. Platform discovery is supplied as a declarative `HardwareCapabilityProfile`; platform APIs, drivers, cryptographic keys, and hardware controllers remain outside these modules.

## Hardware policy derivation

`AdaptiveSafetyPlatformBridge` converts an explicit inventory into a `SafetyPolicy` while taking physical bounds and evidence age from the caller. It does not infer unavailable hardware, silently weaken physical safety, or choose arbitrary physical limits.

- Non-actuated hosts require only installed battery/thermal sensors that are declared as such.
- Actuated hosts require declared force and collision sensors. If either role is not discovered, an impossible-to-satisfy sentinel sensor ID is retained in the policy so the evaluator fails closed.
- Authentication support is advertised only when a hardware keystore is present and all requested factor families are declared.

A production platform must discover and authenticate hardware facts using trusted native platform code. The profile is data, not proof of authenticity.

## Durable anti-replay state

`FileBackedSequenceReplayGuard` stores the highest accepted sequence per session in a versioned binary record with a SHA-256 corruption checksum. Each acceptance writes a sibling temporary file, forces its contents, atomically replaces the state file, and forces the parent directory where supported. Corrupt or unsupported state fails closed; it is never reset to an empty replay history.

The checksum detects accidental corruption, not a malicious rewrite by an attacker who can replace both data and checksum. Production deployments must protect the file with platform ownership/permissions and, where required by the threat model, an authenticated integrity key held by a hardware-backed keystore. Multi-process writers require a platform-level exclusive lock.

## Canonical durable store

`FileBackedCognitiveCanonicalStore` implements `CognitiveCanonicalStore` using a dedicated caller-selected file path. Each transaction is applied to an isolated in-memory candidate snapshot; only after domain validation succeeds is the complete snapshot written, forced, and atomically moved into place. The live in-memory view changes only after durable replacement succeeds.

Every stored canonical record retains its canonical envelope and SHA-256 fingerprint. On startup and backup restoration, the complete manifest and each registered codec/object identity are validated before the store becomes active. Corruption fails closed. Backup restoration validates the candidate before replacing the current file.

The directory must be dedicated to this store and must not be the directory containing `laya_unified.db`, `laya_memory_fts.db`, `cognitive_memory.db`, `memoire_journal.md`, or `embeddings.jsonl`. This adapter does not encrypt payloads; the platform must enforce restrictive filesystem permissions and supply any encryption/key-management layer required by its security policy. The access controller remains mandatory.

## Legacy comparison bridge

`LegacyVaultReadOnlyBridge` accepts explicit file paths and a mandatory `ZoneId`. It opens only the already-existing FTS database with SQLite read-only mode and executes a SELECT against `memory_fts`. It does not instantiate `CognitiveMemoryVault`, invoke `ensureLegacyDbMigrated()`, call `ensureSchema()`, or access write APIs. Journal and embedding sidecars are fingerprinted read-only before and after comparison.

The bridge is a diagnostic/comparative reader only. Its result does not trigger migration, durable writes, deletion, or changes to the historical timestamp interpretation.

## CI

The workflow runs pure JVM tests for `:cognition-core` and `:safety-core`. If the hosted runner exposes `ANDROID_HOME`, it additionally runs `:app:testDebugUnitTest`. The app depends on both pure modules without changing SDK levels or existing application dependencies.
