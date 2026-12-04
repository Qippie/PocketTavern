package com.pockettavern.app.data.remote.imagegen

import com.pockettavern.app.domain.model.CustomImageWorkflowDefinition
import com.pockettavern.app.domain.model.ForgeGenerationParams
import com.pockettavern.app.domain.model.GenerationState
import com.pockettavern.app.domain.model.ImageGenBackendType
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

/** Runs unchanged on the original PR commit and the fixed commit. */
class ComfyUiCheckpointOriginalRegressionTest {
    private val graph = """
        {
          "3":{"class_type":"KSampler","inputs":{
            "seed":1,"steps":12,"cfg":5.0,"sampler_name":"euler","scheduler":"normal",
            "positive":["6",0],"negative":["7",0],"latent_image":["5",0],"model":["4",0]
          }},
          "4":{"class_type":"CheckpointLoaderSimple","inputs":{"ckpt_name":"original.safetensors"}},
          "5":{"class_type":"EmptyLatentImage","inputs":{"width":512,"height":512,"batch_size":1}},
          "6":{"class_type":"CLIPTextEncode","inputs":{"text":"old positive","clip":["4",1]}},
          "7":{"class_type":"CLIPTextEncode","inputs":{"text":"old negative","clip":["4",1]}},
          "8":{"class_type":"VAEDecode","inputs":{"samples":["3",0],"vae":["4",2]}},
          "9":{"class_type":"SaveImage","inputs":{"filename_prefix":"test","images":["8",0]}}
        }
    """.trimIndent()

    @Test fun globalCustomWorkflowIgnoresStaleSdWebUiCheckpoint() = runBlocking {
        // The SD WebUI setting is not an explicit ComfyUI checkpoint selection.
        val config = integrationConfig(ImageGenBackendType.COMFYUI).copy(
            activeBackend = ImageGenBackendType.COMFYUI.name,
            sdModel = "stale-webui-checkpoint.safetensors",
            customWorkflows = mapOf(
                ImageGenBackendType.COMFYUI.name to
                    CustomImageWorkflowDefinition("imported-comfyui.json", graph)
            )
        )
        val fake = FakeImageHttp(::simulatedImageSuccess)
        val states = simulatedBackend(ImageGenBackendType.COMFYUI, fake.client, config)
            .generate(ForgeGenerationParams(prompt = "portrait", seed = 123)).toList()

        assertTrue("Unexpected ComfyUI result: $states", states.last() is GenerationState.Complete)
        val sent = Json.parseToJsonElement(fake.requests.first().jsonBodyText()).jsonObject
            .getValue("prompt").jsonObject
        val checkpoint = sent.getValue("4").jsonObject.getValue("inputs").jsonObject
            .getValue("ckpt_name").jsonPrimitive.content
        assertEquals("original.safetensors", checkpoint)
        assertFalse(sent.toString().contains("stale-webui-checkpoint.safetensors"))
    }

}
