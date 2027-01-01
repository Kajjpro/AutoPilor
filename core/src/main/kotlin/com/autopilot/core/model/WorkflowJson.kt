package com.autopilot.core.model

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

object WorkflowJson {
    val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
        classDiscriminator = "type"
    }

    fun encode(workflow: Workflow): String = json.encodeToString(workflow)

    /** @throws IllegalArgumentException when the text is not a valid workflow. */
    fun decode(text: String): Workflow = json.decodeFromString(text)
}
