# SQLite Knowledge Repositories v1

## Scope

This tranche adds pure-JVM read adapters for two externally generated SQLite databases:

- lexicon_fr.db: morphology, psycholinguistic profiles and FTS5 semantic associations.
- annuaire_rom.db: ROME v463 occupation records, appellations, competencies, knowledge and FTS5 search.

The database files are external runtime data. No .db, dump, corpus or generated index is stored in Git.

## Read-only boundary

SqliteReadOnlyDatabase.openReadOnly(Path) opens SQLite JDBC with URI mode=ro and enables PRAGMA query_only=ON. The repository surface exposes only fixed SELECT/PRAGMA statements with bound parameters; user text is never interpolated into SQL. FTS5 user input is reduced to Unicode letter/number tokens, individually quoted, and joined with AND, so FTS operators and syntax cannot be injected.

A caller that injects an existing Connection must provide an isolated connection and must not share it with code allowed to change connection pragmas. Production filesystem callers should prefer openReadOnly.

The repository layer is pure JVM and has no Android, Room, network, model, scheduler or background-task dependency. Android integration is provided by app-side AndroidSqliteReadOnlyQueryPort, which opens an existing filesystem path with SQLiteDatabase.OPEN_READONLY and enables PRAGMA query_only. The application owns any explicit asset-to-private-file copy before opening; this adapter never copies, mutates, or bundles either database.

## Lexicon adapter

SqliteLexiconRepository:

- searchMorphology uses indexed exact lookups on lexique.mot and lexique.lemme.
- searchLexicalRecords maps morphology rows to LexicalEtymologyRecord, applying the same closed primitive projection dictionary as LexiqueV4StreamingImporter.
- psycholinguisticProfile returns every supplied profile field without replacing SQL NULL with zero.
- searchSemanticAssociations joins fts_concepts to concepts and supports accent-insensitive matching through the database's unicode61 remove_diacritics 2 tokenizer.

The schema contains no etymological-root columns; the repository therefore does not invent a root and marks its root kind OTHER.

## ROME adapter and safety

SqliteRomeRepository:

- occupationByCode uses the metiers.code_rome primary key.
- Appellations are loaded by indexed code_rome.
- Nested JSON references are resolved against competences.code_ogr and savoirs.code_ogr.
- search uses fts_rome for métier, appellation, competency and knowledge discovery.
- Context, sector, mobility, transition and access metadata are preserved in concept definitions or competency context.
- Identifiers are deterministic UUID name-based values from UUID.nameUUIDFromBytes and stable ROME v463 namespace strings.

Every hydrated CognitiveCompetency is explicitly constructed with CompetencyApprovalStatus.DRAFT and exactly one initial CompetencyValidationTest whose outcome is NOT_RUN. Repository search and hydration do not create an authorization token, approve a skill, execute a method, or provide an actuator command. A separate human-governed validation process remains mandatory.

## Tests

SqliteKnowledgeRepositoriesTest creates temporary in-memory SQLite databases with the stated table layouts and FTS5 tokenizer configuration. It checks indexed morphology lookup, complete profile mapping, accent-insensitive semantic/ROME search, quoted FTS handling, query-only write rejection, stable identifiers, and the mandatory DRAFT/NOT_RUN invariant.

The test driver (org.xerial:sqlite-jdbc) is test-runtime-only; it is not a production dependency of cognition-core. A JVM deployment that chooses JdbcSqliteReadOnlyQueryPort/openReadOnly must supply its own compatible SQLite JDBC driver. Android uses AndroidSqliteReadOnlyQueryPort and does not require that JDBC driver.
