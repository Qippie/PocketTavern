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
    /** A style-only edit must not depend on the server's current checkpoint list. */
    internal fun withDialogSelection(
        requestedPolicy: ComfyUiModelPolicy,
        model: String,
        availableModels: List<String>
    ): ComfyUiModelSelection {
        if (requestedPolicy == policy && model == selectedModel &&
            (policy == ComfyUiModelPolicy.WORKFLOW || model.isNotBlank())
        ) return this

        val available = model.isNotBlank() && model in availableModels
        require(requestedPolicy != ComfyUiModelPolicy.SELECTED || available) {
            "Choose an available ComfyUI model or use the workflow model."
        }
        return ComfyUiModelSelection(requestedPolicy, if (available) model else selectedModel)
    }

    fun explicitCheckpoint(): String? = when (policy) {
        ComfyUiModelPolicy.WORKFLOW -> null
        ComfyUiModelPolicy.SELECTED -> selectedModel.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Select a ComfyUI checkpoint or use the workflow model.")
    }
}
