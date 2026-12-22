package com.pockettavern.app.data.remote.imagegen

import com.pockettavern.app.domain.model.*
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ComfyUiCheckpointOverridePolicyTest {
    private val graph = """{"3":{"class_type":"KSampler","inputs":{"model":["4",0]}},"4":{"class_type":"CheckpointLoaderSimple","inputs":{"ckpt_name":"original.safetensors"}},"5":{"class_type":"SaveImage","inputs":{"filename_prefix":"test"}}}"""
    private val selected = ComfyUiModelSelection(ComfyUiModelPolicy.SELECTED, "selected.safetensors")
    private fun config() = integrationConfig(ImageGenBackendType.COMFYUI).copy(activeBackend = "COMFYUI",
        customWorkflows = mapOf("COMFYUI" to CustomImageWorkflowDefinition("graph", graph)))
    private fun request(selection: ComfyUiModelSelection? = null) = ForgeGenerationParams("portrait",
        comfyUiModelSelectionOverride = selection)
    private fun readCheckpoint(body: String): String = Json.parseToJsonElement(body).jsonObject
        .getValue("prompt").jsonObject.getValue("4").jsonObject.getValue("inputs").jsonObject
        .getValue("ckpt_name").jsonPrimitive.content
    private fun server(model: String = "selected.safetensors", code: Int = 200) = FakeImageHttp { request ->
        if (request.url.encodedPath == "/object_info/CheckpointLoaderSimple") {
            FakeImageReply.json("""{"CheckpointLoaderSimple":{"input":{"required":{"ckpt_name":[["$model"]]}}}}""", code)
        } else simulatedImageSuccess(request)
    }
    @Test fun styleOnlySaveKeepsSelectionWhenModelListIsEmptyOrOffline() {
        assertSame(selected, selected.withDialogSelection(selected.policy, selected.selectedModel, emptyList()))
    }

    @Test fun styleOnlySaveKeepsRemovedModelWithoutSelectingAnother() {
        assertSame(selected, selected.withDialogSelection(selected.policy, selected.selectedModel, listOf("other")))
    }

    @Test fun switchingToRememberedButUnavailableModelIsNotAStyleOnlySave() {
        val workflow = selected.copy(policy = ComfyUiModelPolicy.WORKFLOW)
        assertThrows(IllegalArgumentException::class.java) {
            workflow.withDialogSelection(selected.policy, selected.selectedModel, emptyList())
        }
    }

    @Test fun changedModelMustBeAvailableAndNonBlank() {
        assertThrows(IllegalArgumentException::class.java) {
            selected.copy(selectedModel = "").withDialogSelection(selected.policy, "", emptyList())
        }
        for (invalid in listOf("", " ", "missing", "OTHER")) {
            assertThrows(IllegalArgumentException::class.java) {
                selected.withDialogSelection(selected.policy, invalid, listOf("other"))
            }
        }
        assertEquals(selected.copy(selectedModel = "other"),
            selected.withDialogSelection(selected.policy, "other", listOf("other")))
    }

    @Test fun offlineSwitchToWorkflowKeepsRememberedModelWithoutUsingIt() {
        val workflow = selected.withDialogSelection(ComfyUiModelPolicy.WORKFLOW, selected.selectedModel, emptyList())
        assertEquals(selected.selectedModel, workflow.selectedModel)
        assertNull(workflow.explicitCheckpoint())
        assertEquals(selected, workflow.withDialogSelection(selected.policy, selected.selectedModel, listOf(selected.selectedModel)))
    }

    @Test fun unchangedWorkflowDoesNotCreateAnOverrideOrPickFirstModel() {
        val workflow = ComfyUiModelSelection()
        assertSame(workflow, workflow.withDialogSelection(workflow.policy, "", listOf("other")))
    }

    @Test fun explicitSelectionReachesPostPrompt() = runBlocking {
        val fake = server()
        val states = simulatedBackend(ImageGenBackendType.COMFYUI, fake.client, config())
            .generate(request(selected)).toList()
        assertTrue(states.toString(), states.last() is GenerationState.Complete)
        assertEquals("selected.safetensors", readCheckpoint(fake.requests.single { it.url.encodedPath == "/prompt" }.jsonBodyText()))
    }
    @Test fun workflowPolicyNeverFetchesModelsOrUsesRememberedSelection() = runBlocking {
        val fake = server()
        val states = simulatedBackend(ImageGenBackendType.COMFYUI, fake.client, config())
            .generate(request(selected.copy(policy = ComfyUiModelPolicy.WORKFLOW))).toList()
        assertTrue(states.last() is GenerationState.Complete)
        assertEquals("original.safetensors", readCheckpoint(fake.requests.first().jsonBodyText()))
        assertFalse(fake.requests.any { it.url.encodedPath.startsWith("/object_info") })
    }
    @Test fun missingModelDoesNotSubmitPrompt() = runBlocking {
        val fake = server("different.safetensors")
        val states = simulatedBackend(ImageGenBackendType.COMFYUI, fake.client, config())
            .generate(request(selected)).toList()
        assertTrue(states.last() is GenerationState.Error)
        assertFalse(fake.requests.any { it.url.encodedPath == "/prompt" })
    }
    @Test fun httpFailureDoesNotSubmitPrompt() = runBlocking {
        val fake = server(code = 503)
        val states = simulatedBackend(ImageGenBackendType.COMFYUI, fake.client, config())
            .generate(request(selected)).toList()
        assertTrue(states.last() is GenerationState.Error)
        assertFalse(fake.requests.any { it.url.encodedPath == "/prompt" })
    }
    @Test fun absentCharacterPolicyPreservesWorkflowCheckpoint() {
        val resolved = CharacterImageWorkflowResolver.resolve(config(), ForgeGenerationParams("portrait"), null)
        assertEquals(ComfyUiModelSelection(), resolved.comfyUiModelSelectionOverride)
    }
    @Test fun characterSelectionAppliesToInheritedGlobalWorkflow() {
        val resolved = CharacterImageWorkflowResolver.resolve(config(), ForgeGenerationParams("portrait"),
            CharacterImageWorkflowSettings(comfyUiModelSelection = selected))
        assertNull(resolved.workflowModeOverride)
        assertEquals(selected, resolved.comfyUiModelSelectionOverride)
    }
    @Test fun ownWorkflowUsesCharacterSelectionInsteadOfGlobalWorkflow() = runBlocking {
        val own = graph.replace("original.safetensors", "own.safetensors").replace("test", "own-prefix")
        val prefs = CharacterImageWorkflowSettings(workflowModes = mapOf("COMFYUI" to "CUSTOM"),
            customWorkflows = mapOf("COMFYUI" to CustomImageWorkflowDefinition("own", own)),
            comfyUiModelSelection = selected)
        val resolved = CharacterImageWorkflowResolver.resolve(config(), ForgeGenerationParams("portrait"), prefs)
        assertEquals(own, resolved.customWorkflowOverride)
        val fake = server()
        val states = simulatedBackend(ImageGenBackendType.COMFYUI, fake.client, config()).generate(resolved).toList()
        assertTrue(states.toString(), states.last() is GenerationState.Complete)
        val sent = fake.requests.single { it.url.encodedPath == "/prompt" }.jsonBodyText()
        assertEquals("selected.safetensors", readCheckpoint(sent))
        assertTrue(sent.contains("own-prefix"))
        assertTrue(own.contains("own.safetensors"))
    }
    @Test fun separateCharacterRecordsNeverSharePolicy() {
        val a = CharacterImageWorkflowSettings(comfyUiModelSelection = selected)
        val b = CharacterImageWorkflowSettings()
        val data = CharacterImageWorkflowFile(mapOf("a.png" to a, "b.png" to b))
        assertEquals(selected, CharacterImageWorkflowResolver.resolve(config(), ForgeGenerationParams("portrait"), data.characters["a.png"]).comfyUiModelSelectionOverride)
        assertEquals(ComfyUiModelPolicy.WORKFLOW, CharacterImageWorkflowResolver.resolve(config(), ForgeGenerationParams("portrait"), data.characters["b.png"]).comfyUiModelSelectionOverride?.policy)
    }
    @Test fun explicitCharacterWorkflowPolicyDoesNotOverrideCheckpoint() {
        val resolved = CharacterImageWorkflowResolver.resolve(config(), ForgeGenerationParams("portrait"),
            CharacterImageWorkflowSettings(comfyUiModelSelection = selected.copy(policy = ComfyUiModelPolicy.WORKFLOW)))
        assertNull(resolved.comfyUiModelSelectionOverride?.explicitCheckpoint())
    }
    @Test fun standardDoesNotApplyCharacterSelection() {
        val resolved = CharacterImageWorkflowResolver.resolve(config(), ForgeGenerationParams("portrait"),
            CharacterImageWorkflowSettings(workflowModes = mapOf("COMFYUI" to "STANDARD"), comfyUiModelSelection = selected))
        assertNull(resolved.comfyUiModelSelectionOverride)
    }
    @Test fun oldCharacterJsonHasNoExplicitSelection() {
        val decoded = Json.decodeFromString(CharacterImageWorkflowSettings.serializer(), "{}")
        assertNull(decoded.comfyUiModelSelection)
    }
    @Test fun oldCharacterWithoutPolicyUsesWorkflowModel() {
        val decoded = Json.decodeFromString(CharacterImageWorkflowSettings.serializer(), "{}")
        val resolved = CharacterImageWorkflowResolver.resolve(config(), ForgeGenerationParams("portrait"), decoded)
        assertEquals(ComfyUiModelPolicy.WORKFLOW, resolved.comfyUiModelSelectionOverride?.policy)
    }
    @Test fun persistedCharacterPolicyRoundTrip() {
        val data = CharacterImageWorkflowFile(mapOf("a.png" to CharacterImageWorkflowSettings(comfyUiModelSelection = selected),
            "b.png" to CharacterImageWorkflowSettings(comfyUiModelSelection = ComfyUiModelSelection())))
        assertEquals(data, Json.decodeFromString(CharacterImageWorkflowFile.serializer(), Json.encodeToString(CharacterImageWorkflowFile.serializer(), data)))
    }
    @Test fun multipleCheckpointsRejected() {
        val parsed = Json.parseToJsonElement(graph).jsonObject
        val ambiguous = JsonObject(parsed + ("99" to parsed.getValue("4")))
        assertThrows(IllegalArgumentException::class.java) { ComfyUiCheckpointOverride.apply(ambiguous, "other.safetensors") }
    }
    @Test fun loraRouteKeepsLoraParameters() {
        val parsed = Json.parseToJsonElement(graph).jsonObject
        val lora = Json.parseToJsonElement("""{"class_type":"LoraLoaderModelOnly","inputs":{"model":["4",0],"lora_name":"eyes.safetensors","strength_model":0.6}}""").jsonObject
        val sampler = parsed.getValue("3").jsonObject
        val link = JsonArray(listOf(JsonPrimitive("10"), JsonPrimitive(0)))
        val inputs = JsonObject(sampler.getValue("inputs").jsonObject + ("model" to link))
        val withLora = JsonObject(parsed + ("10" to lora) + ("3" to JsonObject(sampler + ("inputs" to inputs))))
        val changed = ComfyUiCheckpointOverride.apply(withLora, "other.safetensors")
        assertEquals(lora, changed.getValue("10"))
        assertEquals(withLora.getValue("3"), changed.getValue("3"))
    }
    @Test fun unsupportedModelRoutingIsRejected() {
        val parsed = Json.parseToJsonElement(graph).jsonObject
        val sampler = parsed.getValue("3").jsonObject
        val link = JsonArray(listOf(JsonPrimitive("missing"), JsonPrimitive(0)))
        val inputs = JsonObject(sampler.getValue("inputs").jsonObject + ("model" to link))
        val unsupported = JsonObject(parsed + ("3" to JsonObject(sampler + ("inputs" to inputs))))
        assertThrows(IllegalArgumentException::class.java) { ComfyUiCheckpointOverride.apply(unsupported, "other.safetensors") }
    }
    @Test fun emptySelectedModelDoesNotContactServer() = runBlocking {
        val fake = server()
        val states = simulatedBackend(ImageGenBackendType.COMFYUI, fake.client, config())
            .generate(request(selected.copy(selectedModel = ""))).toList()
        assertTrue(states.last() is GenerationState.Error)
        assertTrue(fake.requests.isEmpty())
    }
    @Test fun standardWorkflowRemainsUnchanged() = runBlocking {
        val fake = server()
        val standard = config().copy(workflowModes = emptyMap())
        val states = simulatedBackend(ImageGenBackendType.COMFYUI, fake.client, standard)
            .generate(request(selected)).toList()
        assertTrue(states.last() is GenerationState.Complete)
        assertEquals("v1-5-pruned-emaonly.safetensors", readCheckpoint(fake.requests.first().jsonBodyText()))
        assertFalse(fake.requests.any { it.url.encodedPath.startsWith("/object_info") })
    }
    @Test fun characterOverrideActuallyReachesPostPrompt() = runBlocking {
        val fake = server()
        val config = config()
        val resolved = CharacterImageWorkflowResolver.resolve(config, ForgeGenerationParams("portrait"),
            CharacterImageWorkflowSettings(comfyUiModelSelection = selected))
        val states = simulatedBackend(ImageGenBackendType.COMFYUI, fake.client, config).generate(resolved).toList()
        assertTrue(states.last() is GenerationState.Complete)
        assertEquals("selected.safetensors", readCheckpoint(fake.requests.single { it.url.encodedPath == "/prompt" }.jsonBodyText()))
    }
    @Test fun arbitraryNodeIdentifiersAndCheckpointNames() {
        val loader = "loader-" + java.util.UUID.randomUUID()
        val sampler = "sampler-" + java.util.UUID.randomUUID()
        val original = "nested/" + java.util.UUID.randomUUID() + ".safetensors"
        val selected = "other folder/" + java.util.UUID.randomUUID() + ".safetensors"
        val parsed = JsonObject(mapOf(
            loader to buildJsonObject { put("class_type", "CheckpointLoaderSimple"); putJsonObject("inputs") { put("ckpt_name", original) } },
            sampler to buildJsonObject { put("class_type", "KSampler"); putJsonObject("inputs") { put("model", JsonArray(listOf(JsonPrimitive(loader), JsonPrimitive(0)))) } }
        ))
        val changed = ComfyUiCheckpointOverride.apply(parsed, selected)
        assertEquals(selected, changed.getValue(loader).jsonObject.getValue("inputs").jsonObject.getValue("ckpt_name").jsonPrimitive.content)
        assertEquals(original, parsed.getValue(loader).jsonObject.getValue("inputs").jsonObject.getValue("ckpt_name").jsonPrimitive.content)
        assertEquals(parsed.getValue(sampler), changed.getValue(sampler))
    }
    @Test fun cyclicLoraRouteRejected() {
        val parsed = Json.parseToJsonElement(graph).jsonObject
        val sampler = parsed.getValue("3").jsonObject
        val link = JsonArray(listOf(JsonPrimitive("loop"), JsonPrimitive(0)))
        val lora = buildJsonObject { put("class_type", "LoraLoaderModelOnly"); putJsonObject("inputs") { put("model", link) } }
        val inputs = JsonObject(sampler.getValue("inputs").jsonObject + ("model" to link))
        val cyclic = JsonObject(parsed + ("loop" to lora) + ("3" to JsonObject(sampler + ("inputs" to inputs))))
        assertThrows(IllegalArgumentException::class.java) { ComfyUiCheckpointOverride.apply(cyclic, "other.safetensors") }
    }
    @Test fun secondSamplerOnUnknownModelRouteRejected() {
        val parsed = Json.parseToJsonElement(graph).jsonObject
        val second = buildJsonObject { put("class_type", "KSampler"); putJsonObject("inputs") { put("model", JsonArray(listOf(JsonPrimitive("unknown"), JsonPrimitive(0)))) } }
        assertThrows(IllegalArgumentException::class.java) { ComfyUiCheckpointOverride.apply(JsonObject(parsed + ("second" to second)), "other.safetensors") }
    }
    @Test fun multipleSamplersUsingSameLoaderPreserveConnections() {
        val parsed = Json.parseToJsonElement(graph).jsonObject
        val shared = JsonObject(parsed + ("second" to parsed.getValue("3")))
        val changed = ComfyUiCheckpointOverride.apply(shared, "other.safetensors")
        assertEquals(shared.getValue("second"), changed.getValue("second"))
    }
    @Test fun workflowModeDoesNotRequireKnownModelTopology() = runBlocking {
        val fake = server()
        val original = integrationTemplate(ImageGenBackendType.COMFYUI)
        val configured = config().copy(customWorkflows = mapOf("COMFYUI" to CustomImageWorkflowDefinition("graph", original)))
        val states = simulatedBackend(ImageGenBackendType.COMFYUI, fake.client, configured).generate(ForgeGenerationParams("portrait")).toList()
        assertTrue(states.last() is GenerationState.Complete)
        assertFalse(fake.requests.any { it.url.encodedPath.startsWith("/object_info") })
    }
    @Test fun generationWithoutCharacterSelectionPreservesCheckpoint() = runBlocking {
        val fake = server()
        val states = simulatedBackend(ImageGenBackendType.COMFYUI, fake.client, config())
            .generate(request()).toList()
        assertTrue(states.toString(), states.last() is GenerationState.Complete)
        assertEquals("original.safetensors", readCheckpoint(fake.requests.single { it.url.encodedPath == "/prompt" }.jsonBodyText()))
        assertFalse(fake.requests.any { it.url.encodedPath.startsWith("/object_info") })
    }
    @Test fun nonComfyUiDoesNotInheritComfyUiPolicy() {
        val other = config().copy(activeBackend = "SD_WEBUI")
        val resolved = CharacterImageWorkflowResolver.resolve(other, ForgeGenerationParams("portrait"),
            CharacterImageWorkflowSettings(comfyUiModelSelection = selected))
        assertNull(resolved.comfyUiModelSelectionOverride)
    }
    @Test fun generationUsesSameSnapshotForModelLookupAndPrompt() = runBlocking {
        val fake = server()
        val backend = ComfyUiBackend(fake.client, config().copy(comfyuiUrl = "https://old.example.invalid"))
        val snapshot = config().copy(comfyuiUrl = "https://new.example.invalid")
        val states = backend.generateWithConfig(request(selected), snapshot).toList()
        assertTrue(states.toString(), states.last() is GenerationState.Complete)
        assertTrue(fake.requests.isNotEmpty())
        assertTrue(fake.requests.all { it.url.host == "new.example.invalid" })
        assertEquals("selected.safetensors", readCheckpoint(fake.requests.single { it.url.encodedPath == "/prompt" }.jsonBodyText()))
    }
    @Test fun directGraphPreservesConnectionsAndOriginal() {
        val parsed = Json.parseToJsonElement(graph).jsonObject
        val changed = ComfyUiCheckpointOverride.apply(parsed, "other.safetensors")
        assertEquals(parsed.getValue("3"), changed.getValue("3"))
        assertEquals(parsed.getValue("5"), changed.getValue("5"))
        assertEquals("original.safetensors", parsed.getValue("4").jsonObject.getValue("inputs").jsonObject.getValue("ckpt_name").jsonPrimitive.content)
    }
}
