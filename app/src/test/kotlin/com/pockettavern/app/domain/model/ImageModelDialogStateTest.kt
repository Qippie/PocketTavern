package com.pockettavern.app.domain.model

import org.junit.Assert.*
import org.junit.Test

class ImageModelDialogStateTest {
    private val opened = ImageModelDialogState(
        revision = 1, settingsRevision = 2, characterRevision = 3, characterFile = "a.png",
        backend = ImageGenBackendType.COMFYUI, comfyUrl = "https://a.invalid",
        mode = "CUSTOM", workflow = "first", selection = ComfyUiModelSelection()
    )

    @Test fun unchangedDialogAcceptsEqualSnapshot() {
        opened.requireCurrent(opened.copy())
        assertTrue(opened.custom)
    }

    @Test fun staleRepliesCannotCommitForAnotherContext() {
        listOf(
            opened.copy(revision = 2),
            opened.copy(characterFile = "b.png"),
            opened.copy(backend = ImageGenBackendType.SD_WEBUI),
            opened.copy(comfyUrl = "https://b.invalid"),
            opened.copy(mode = "STANDARD"),
            opened.copy(workflow = "second"),
            opened.copy(selection = ComfyUiModelSelection(ComfyUiModelPolicy.SELECTED, "other"))
        ).forEach { changed ->
            assertThrows(IllegalArgumentException::class.java) { opened.requireCurrent(changed) }
        }
    }

    @Test fun switchingAwayAndBackStillExpiresDialog() {
        assertThrows(IllegalArgumentException::class.java) {
            opened.requireCurrent(opened.copy(settingsRevision = 4))
        }
        assertThrows(IllegalArgumentException::class.java) {
            opened.requireCurrent(opened.copy(characterRevision = 5))
        }
    }

    @Test fun standardDialogCannotBecomeAForgeSwitch() {
        val standard = opened.copy(mode = "STANDARD", selection = null)
        assertFalse(standard.custom)
        assertThrows(IllegalArgumentException::class.java) {
            standard.requireCurrent(standard.copy(backend = ImageGenBackendType.SD_WEBUI))
        }
    }

    @Test fun invalidationBeforeFileReplacementPreventsWrite() {
        val lifetime = ImageModelDialogLifetime()
        val revision = lifetime.revision
        var writes = 0
        lifetime.invalidate()
        assertThrows(IllegalArgumentException::class.java) {
            lifetime.commit(revision) { writes++ }
        }
        assertEquals(0, writes)
        lifetime.commit(lifetime.revision) { writes++ }
        assertEquals(1, writes)
    }
}
