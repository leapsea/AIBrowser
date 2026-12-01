package com.leapsea.aibrowser.domain.autobrowse

data class RedEnvelopePageSnapshot(
    val found: Boolean,
    val exhausted: Boolean,
    val remainingText: String,
)

interface TopicReplyHistory {
    /** 原子预留 URL；已回复或正在提交时返回 false。 */
    fun tryBegin(topicUrl: String): Boolean

    /** 只有服务端确认创建了回复才写入已回复列表。 */
    fun markReplied(topicUrl: String)

    /** 明确未创建回复时释放占位，允许后续再试。 */
    fun markFailed(topicUrl: String)
}

class RedEnvelopeReplyPolicy {
    fun isClaimable(snapshot: RedEnvelopePageSnapshot): Boolean {
        if (!snapshot.found || snapshot.exhausted) return false
        val remaining = NUMBER.find(snapshot.remainingText)?.value?.toIntOrNull() ?: return false
        return remaining > 0
    }

    fun selectComment(comments: List<String>, topicId: String): String {
        require(comments.isNotEmpty())
        val index = Math.floorMod(topicId.hashCode(), comments.size)
        return comments[index]
    }

    private companion object {
        val NUMBER = Regex("[0-9]+")
    }
}
