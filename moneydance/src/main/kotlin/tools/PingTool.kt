package com.moneydance.modules.features.moneylens.tools

import com.fasterxml.jackson.databind.ObjectMapper
import com.moneydance.modules.features.moneylens.AccountRepository
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification
import io.modelcontextprotocol.spec.McpSchema

class PingTool(
    private val accountRepository: AccountRepository,
    objectMapper: ObjectMapper,
    private val serverVersion: String,
) {
    private val inputSchema = SchemaLoader.loadInputSchema(objectMapper, "ping-request.schema.json")
    private val outputSchema = SchemaLoader.loadOutputSchema(objectMapper, "ping-response.schema.json")

    val spec: SyncToolSpecification by lazy {
        SyncToolSpecification
            .builder()
            .tool(
                McpSchema.Tool
                    .builder()
                    .name("ping")
                    .inputSchema(inputSchema)
                    .outputSchema(outputSchema)
                    .description(
                        "Test connectivity to Moneydance. Returns server status, Moneydance version/build, " +
                            "the currently open data file name, and base currency.",
                    ).build(),
            ).callHandler { _, _ ->
                val result = accountRepository.ping(serverVersion)
                McpSchema.CallToolResult
                    .builder()
                    .structuredContent(result)
                    .build()
            }.build()
    }
}
