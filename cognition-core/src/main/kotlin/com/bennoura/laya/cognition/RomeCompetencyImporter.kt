package com.bennoura.laya.cognition

/** SQLite-hydrated ROME occupation and its strictly non-executable competency drafts. */
public data class RomeImportedOccupation(
    public val romeCode: String,
    public val concept: CognitiveConcept,
    public val competencies: List<CognitiveCompetency>
)
