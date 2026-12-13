package com.bennoura.laya.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SavedChatArchiveCodecTest {
    @Test
    fun roundTripsMultipleMessagesIncludingMarkdownHeadingsAndBackslashes() {
        val messages = listOf(
            ChatEntry(
                isUser = true,
                title = "Toi",
                body = "Première ligne\n### Un titre écrit par l'utilisateur\nChemin : C:\\temp\\laya\n"
            ),
            ChatEntry(isUser = false, title = "Laya", body = ""),
            ChatEntry(
                isUser = false,
                title = "Laya (Live)",
                body = "Réponse avec **Markdown** et une dernière ligne.\n\n"
            )
        )

        assertEquals(messages, SavedChatArchiveCodec.decode(SavedChatArchiveCodec.encode(messages)))
    }

    @Test
    fun recognizesLiveUserMessagesAsUserEntries() {
        val message = ChatEntry(isUser = true, title = "Toi (Live)", body = "Transcription vocale")

        assertEquals(listOf(message), SavedChatArchiveCodec.decode(SavedChatArchiveCodec.encode(listOf(message))))
    }

    @Test
    fun emptyArchiveDecodesToNoMessages() {
        assertEquals(emptyList<ChatEntry>(), SavedChatArchiveCodec.decode(""))
    }
}
