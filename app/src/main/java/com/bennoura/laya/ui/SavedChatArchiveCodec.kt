package com.bennoura.laya.ui

/**
 * Stable text codec for saved conversations.
 *
 * Message delimiters are escaped inside message bodies so Markdown headings
 * written by the user cannot be mistaken for a new conversation entry.
 */
internal object SavedChatArchiveCodec {
    fun encode(messages: List<ChatEntry>): String =
        messages.joinToString("\n\n") { entry ->
            val title = entry.title.replace('\n', ' ').replace('\r', ' ').trim()
            "### $title\n${escapeBody(entry.body)}"
        }

    fun decode(markdownBody: String): List<ChatEntry> =
        markdownBody
            .split(Regex("(?=^### )", RegexOption.MULTILINE))
            .map { it.trimStart('\n', '\r') }
            .filter { it.isNotBlank() }
            .map { block ->
                val newline = block.indexOf('\n')
                val header = (if (newline >= 0) block.substring(0, newline) else block)
                    .removePrefix("### ")
                    .trim()
                val rawBody = if (newline >= 0) block.substring(newline + 1).removePrefix("\n") else ""
                val body = rawBody.removeSuffix("\n\n")
                ChatEntry(
                    isUser = header.startsWith("Toi"),
                    title = header,
                    body = unescapeBody(body)
                )
            }

    private fun escapeBody(body: String): String =
        body.replace("\\", "\\\\").replace("\n### ", "\n\\### ")

    private fun unescapeBody(body: String): String =
        body.replace("\n\\### ", "\n### ").replace("\\\\", "\\")
}
