package com.jombantu.app.model

import android.graphics.Rect

data class UiNodeItem(
    val id: Int,
    val text: String,
    val contentDesc: String,
    val bounds: Rect,
    val clickable: Boolean,
    val editable: Boolean,
    val isPassword: Boolean,
    val packageName: String,
    /** True when an editable node had typed content; the raw text itself is never exported. */
    val filled: Boolean = false
) {
    val visibleText: String
        get() = text.ifBlank { contentDesc }
}

enum class GuidanceStatus {
    CONTINUE,
    DONE,
    NEED_VISION,
    SCAM_ALERT,
    PRIVACY_PAUSED,
    ERROR
}

data class GuidanceStepResult(
    val status: GuidanceStatus,
    val targetNodeId: Int?,
    val normalizedBox: IntArray?,
    val spokenInstruction: String,
    val shortLabel: String,
    val scamWarning: String?
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GuidanceStepResult) return false
        return status == other.status &&
            targetNodeId == other.targetNodeId &&
            normalizedBox.contentEquals(other.normalizedBox) &&
            spokenInstruction == other.spokenInstruction &&
            shortLabel == other.shortLabel &&
            scamWarning == other.scamWarning
    }

    override fun hashCode(): Int {
        var result = status.hashCode()
        result = 31 * result + (targetNodeId ?: 0)
        result = 31 * result + (normalizedBox?.contentHashCode() ?: 0)
        result = 31 * result + spokenInstruction.hashCode()
        result = 31 * result + shortLabel.hashCode()
        result = 31 * result + (scamWarning?.hashCode() ?: 0)
        return result
    }
}

data class TranslatedItem(
    val nodeId: Int,
    val originalText: String,
    val translatedText: String,
    val bounds: Rect
)

data class TranslationBatchResult(
    val items: List<TranslatedItem>,
    val scamWarning: String?
)
