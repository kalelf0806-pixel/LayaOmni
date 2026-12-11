# Conversational prefilter and iterative guidance v1

## Scope and boundaries

This tranche adds a pure-JVM, deterministic, read-only conversation prefilter, iterative knowledge resolver and structured guidance-plan builder in \`:cognition-core\`. It does not write to the cognitive vault, SQLite databases, canonical store, or any memory projection. It does not invoke a model, network, scheduler, action interface or actuator.

The caller supplies the evaluation timestamp. No hidden clock, background work or generated identifiers are used.

## Conversational prefilter

\`ConversationalPrefilterEngine\` normalizes a turn, asks \`SqliteLexiconRepository.searchMorphology\` for word/lemma records, removes a closed set of French function words, and retains terms recognized by the closed spatial/mathematical projection vocabulary. It reads psycholinguistic profiles for the resulting lemmas.

The deterministic gate classifies phatic noise, emotional-state language, working hypotheses and factual/conceptual turns. Phatic turns are discarded from long-term intake; emotional states and hypotheses remain transient; factual turns are marked as new or revision candidates according to normalized lemma-key overlap with the caller-supplied recent concept keys. The gate returns a decision only; it performs no persistence.

## Iterative resolver

\`IterativeKnowledgeResolver\` begins with meaningful lemmas, queries ROME FTS5 and Lexique concept/association FTS5, hydrates matching occupation codes, and expands through association and ROME hit terms. Terms, occupation codes and profiles are held in deterministic sorted collections. A caller-configurable positive \`maxIterations\` defaults to five.

The loop stops when a hydrated occupation has at least one method/competency, required resource and risk; when no new term/profile/occupation is discovered; or when the iteration bound is reached. The result records \`iterationsExecuted\` and \`ResolutionStopReason\`.

## Structured guidance and safety

Guidance steps are ordered by ROME domain and competency name. Resources, knowledge and risks are deduplicated and sorted. Spatial and quantitative projections are carried from the original user request.

Every hydrated ROME competency is defensively copied to \`DRAFT\`, with all validation tests reset to \`NOT_RUN\`. The plan always reports \`GUIDANCE_ONLY_UNAPPROVED\`. It explicitly states that a human approval and an independent safety-core validation are required before any physical actuator command. This plan is explanatory material, not an execution proposal or authorization.

## Tests

\`ConversationalPrefilterAndResolverTest\` uses an in-memory query-port fixture with the exact repository schema metadata. It covers phatic rejection, revision-candidate deduplication, retention of the ABOVE primitive, transient emotional/hypothetical turns, two-pass semantic expansion, completeness and convergence stopping, structured plan fields and the ROME DRAFT/NOT_RUN invariant.
