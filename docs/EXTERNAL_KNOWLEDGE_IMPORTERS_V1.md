# External knowledge importers: ROME and Lexique v4

## ROME occupation and competency import

`RomeCompetencyImporter` accepts a JSON array/object export or a header-first CSV/TSV sequence.
For large delimited exports, `streamDelimited` exposes a single-pass lazy sequence and
progressive report; `importDelimited` is a convenience materializer built on that stream.
The stable occupation concept ID is derived from the normalized ROME code, and
`externalUris["rome"]` points to the France Travail Metierscope occupation page.
Each imported savoir-faire becomes a `CognitiveCompetency` linked through
`conceptIds`.

Safety invariant: every imported competency is created as `DRAFT` and contains an initial
`CompetencyValidationTest` with `NOT_RUN`. Importing ROME data never approves a method,
creates an action, or grants permission to execute a physical procedure. Contexts are retained
as preconditions; tools/resources and risks remain separate fields. Theoretical knowledge is
retained in the occupation concept definition.

The importer receives `importedAt` explicitly. It does not read a clock, generate random IDs,
download source data, or write imported records to storage. Source exports belong outside Git.

## Lexique v4 streaming import

`LexiqueV4StreamingImporter.importLines(Sequence<String>)` returns a single-pass lazy
`LexiqueV4ImportStream`. The header is parsed only when iteration begins. Each subsequent
line is parsed and yielded independently; no source file or result corpus is materialized by
the importer. `report()` returns counters as they stand at the point of consumption.

Required header columns identify surface form, lemma and grammatical category. Optional
columns carry language, root, root kind and etymology. TSV, CSV and semicolon-delimited input
are recognized from the header. Empty lines and malformed data rows are skipped and counted.
A malformed or missing required header is rejected because column meaning cannot safely be
inferred.

The projection dictionary is closed and explicit. It maps selected French spatial terms to
`LexicalPrimitiveKind.SPATIAL` and extrema terms to
`LexicalPrimitiveKind.MATHEMATICAL`. Unknown words remain ordinary lexical records with no
projection; no semantic relation is guessed.

The stream is single-pass so counters cannot silently double-count on repeated traversal.
The caller must consume it once and persist/process each yielded record incrementally.

## Validation

Unit tests cover multiple ROME occupations, CSV/TSV parsing, risk/resource preservation,
canonical concept and competency round trips, mandatory DRAFT/NOT_RUN status, lexical
projections, Latin and Ancient Greek roots, malformed/empty rows, lazy report progression,
single-pass behavior and deterministic repeated imports.
