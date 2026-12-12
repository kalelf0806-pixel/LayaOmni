package com.bennoura.laya.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LayaRomeKnowledgeGateTest {
    @Test
    fun generalConversationNeverLoadsRomeOrLexicon() {
        assertFalse(shouldResolveRomeKnowledge(null, null))
        assertFalse(shouldResolveRomeKnowledge("matlab_calc", null))
        assertFalse(shouldResolveRomeKnowledge(null, "matlab_calc"))
    }

    @Test
    fun explicitOrSemanticRomeGuidanceSelectionLoadsKnowledge() {
        assertTrue(shouldResolveRomeKnowledge("rome_guidance", null))
        assertTrue(shouldResolveRomeKnowledge(null, "rome_guidance"))
    }
}
