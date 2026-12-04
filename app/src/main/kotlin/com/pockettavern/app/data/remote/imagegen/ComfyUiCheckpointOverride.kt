package com.pockettavern.app.data.remote.imagegen

import kotlinx.serialization.json.*

/** Only replace a known unambiguous checkpoint. Never rewrite arbitrary ckpt_name fields. */
internal object ComfyUiCheckpointOverride {
    fun apply(graph: JsonObject, checkpoint: String): JsonObject {
        require(checkpoint.isNotBlank()) { "Select a ComfyUI checkpoint." }
        fun kind(node: JsonObject) = (node["class_type"] as? JsonPrimitive)?.contentOrNull
        fun inputs(node: JsonObject) = node["inputs"] as? JsonObject
        val nodes = graph.mapValues { (_, value) -> value as? JsonObject
            ?: throw IllegalArgumentException("Invalid ComfyUI workflow node.") }
        val loaders = nodes.filterValues { kind(it) == "CheckpointLoaderSimple" }
        require(loaders.size == 1) {
            "Cannot override this ComfyUI workflow safely: expected one CheckpointLoaderSimple. Use the workflow model."
        }
        val loaderId = loaders.keys.single()
        val loader = loaders.getValue(loaderId)
        val loaderInputs = requireNotNull(inputs(loader)) { "Checkpoint loader has no inputs." }
        require((loaderInputs["ckpt_name"] as? JsonPrimitive)?.let { it.isString && it.content.isNotBlank() } == true) {
            "Checkpoint loader has no literal checkpoint. Use the workflow model."
        }
        // Accept direct connections and known LoRA nodes; reject unknown routing or cycles.
        fun reachesLoader(link: JsonElement?): Boolean {
            val seen = mutableSetOf<String>()
            var current = link
            while (true) {
                val connection = current as? JsonArray ?: return false
                if (connection.size != 2) return false
                val output = connection[1] as? JsonPrimitive ?: return false
                if (output.isString || output.intOrNull != 0) return false
                val id = (connection[0] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return false
                if (!seen.add(id)) return false
                if (id == loaderId) return true
                val node = nodes[id] ?: return false
                if (kind(node) !in setOf("LoraLoader", "LoraLoaderModelOnly")) return false
                current = inputs(node)?.get("model")
            }
        }
        val samplers = nodes.values.filter { kind(it) in setOf("KSampler", "KSamplerAdvanced") }
        require(samplers.isNotEmpty() && samplers.all {
            reachesLoader(inputs(it)?.get("model"))
        }) { "Cannot identify a shared checkpoint for the sampler(s). Use the workflow model." }
        // A second custom loader with its own checkpoint is ambiguous, even if not a standard loader.
        require(nodes.none { (id, node) -> id != loaderId && inputs(node)?.containsKey("ckpt_name") == true }) {
            "Multiple checkpoint inputs found. Use the workflow model."
        }
        val replacement = JsonObject(loader + ("inputs" to JsonObject(loaderInputs + ("ckpt_name" to JsonPrimitive(checkpoint)))))
        return JsonObject(graph + (loaderId to replacement))
    }
}
