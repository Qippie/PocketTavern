package com.pockettavern.app.domain.model

/** In-memory identity of a Scene Painter selection. Never persisted or sent to JavaScript. */
internal data class ImageModelDialogState(
    val revision: Long,
    val settingsRevision: Long,
    val characterRevision: Long,
    val characterFile: String,
    val backend: ImageGenBackendType,
    val comfyUrl: String,
    val mode: String,
    val workflow: String?,
    val selection: ComfyUiModelSelection?
) {
    val custom: Boolean get() = backend == ImageGenBackendType.COMFYUI && mode == "CUSTOM"

    fun requireCurrent(current: ImageModelDialogState) {
        require(this == current) { "Image settings changed. Reopen Art Style." }
    }
}

/** Only the last local commit step shares a lock with character changes and cancellation. */
internal class ImageModelDialogLifetime {
    @Volatile var revision = 0L
        private set

    @Synchronized fun invalidate() {
        revision++
    }

    @Synchronized fun commit(expected: Long, action: () -> Unit) {
        require(revision == expected) { "Model selection expired. Reopen Art Style." }
        action()
    }
}
