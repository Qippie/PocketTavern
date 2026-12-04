package com.pockettavern.app.domain.model

import kotlinx.serialization.Serializable

/** Independent of the workflow source and of SD WebUI's sdModel. */
@Serializable
enum class ComfyUiModelPolicy { WORKFLOW, SELECTED }

@Serializable
data class ComfyUiModelSelection(
    val policy: ComfyUiModelPolicy = ComfyUiModelPolicy.WORKFLOW,
    val selectedModel: String = ""
) {
    fun explicitCheckpoint(): String? = when (policy) {
        ComfyUiModelPolicy.WORKFLOW -> null
        ComfyUiModelPolicy.SELECTED -> selectedModel.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Select a ComfyUI checkpoint or use the workflow model.")
    }
}
