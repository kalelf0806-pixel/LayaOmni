# Working memory and episodic consolidation — v1

## Scope

This document defines two pure-JVM domain mechanisms. They are inspired by working-memory research (including Baddeley's multicomponent model and Soar's active state), episodic retrieval and contextual memory research (including Kahana), and complementary learning systems (CLS). They are software abstractions, not claims that Laya reproduces biological cognition.

## CognitiveWorkingMemoryBuffer

- One explicitly owned session buffer with a caller-supplied positive capacity.
- Entries can represent active perceptual cues, lexical cues, objectives, intentions or recalled records.
- Each entry is assigned to an explicit Baddeley-inspired subsystem: visuospatial sketchpad, phonological loop, central executive or episodic buffer. Kind/subsystem mismatches are rejected.
- Every entry has a stable ID, explicit creation and expiry instants, optional references and explicit priority.
- Expiration is evaluated only against the caller's `asOf`; no hidden clock, timer, worker or background process exists.
- At capacity, deterministic retention order is priority descending, creation time descending, then stable ID ascending.
- The API only returns a session-local snapshot. It has no durable-store dependency and no promotion operation.
- Session owner controls clearing and disposal. A buffer is not an authoritative record.

## EpisodicToSemanticConsolidator

- The caller explicitly supplies the proposed proposition, domain, scope, concept set and independence-group identity for each episode. The consolidator does not infer semantic equivalence from arbitrary narrative text.
- The minimum number of independent groups is a required argument and must be at least two. Multiple episodes in one independence group count once toward the threshold.
- Every supplied episode must agree on normalized statement, domain, scope and concept set; otherwise no candidate is returned.
- A successful evaluation returns a new candidate claim with status `HYPOTHESIS` or `INFERENCE`, never `CORROBORATED`, and no fabricated evidence links.
- Each source episode is linked by both `DERIVED_FROM` and `OBSERVED_IN` relations. Relation provenance points to the corresponding episode.
- Claim and relation IDs are deterministic from the proposition and source episode IDs. Reordering the same input does not change the proposal.
- Episodes are immutable inputs. The consolidator does not update, delete, merge or persist them. Candidate acceptance and durable storage require a separate explicit operation and review.

## Validation boundaries

Unit tests cover capacity, eviction tie-breaks, expiration boundaries, independent-group thresholds, incoherence, deterministic identity, uncorroborated status and preservation of source episodes. These tests establish deterministic domain behavior; they do not establish scientific validity of any proposed proposition or replace external evidence review.

## Research alignment

- Baddeley: explicit functional channels distinguish verbal/lexical, visuospatial, executive and episodic-buffer content.
- Soar: active objectives and intentions remain explicit working-state references, not implicit durable memories.
- Kahana: episodes remain contextual source records; the consolidation caller must provide explicit source grouping and proposition mapping.
- CLS: repeated independent episodic experiences may produce a semantic candidate, while episodic traces remain preserved. The threshold is supplied by policy and is not hardcoded as a universal cognitive constant.
