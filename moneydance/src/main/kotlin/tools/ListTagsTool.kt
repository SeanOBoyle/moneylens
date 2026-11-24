package com.moneydance.modules.features.moneylens.tools

import com.fasterxml.jackson.databind.ObjectMapper
import com.moneydance.modules.features.moneylens.AccountRepository
import com.moneydance.modules.features.moneylens.toMoneydanceDateInt
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification
import io.modelcontextprotocol.spec.McpSchema

class ListTagsTool(
    private val accountRepository: AccountRepository,
    objectMapper: ObjectMapper,
) {
    private val inputSchema = SchemaLoader.loadInputSchema(objectMapper, "list-tags-request.schema.json")
    private val outputSchema = SchemaLoader.loadOutputSchema(objectMapper, "list-tags-response.schema.json")

    val spec: SyncToolSpecification by lazy {
        SyncToolSpecification
            .builder()
            .tool(
                McpSchema.Tool
                    .builder()
                    .name("list_tags")
                    .inputSchema(inputSchema)
                    .outputSchema(outputSchema)
                    .description(
                        "Lists all transaction tags used across the ledger with usage counts and date ranges. " +
                            "Useful for discovering tags to include or exclude in spending analysis and transaction queries.",
                    ).build(),
            ).callHandler { _, request ->
                try {
                    val args = request.arguments() ?: emptyMap()
                    val minDateInt = (args["min_date"] as? String)?.ifBlank { null }?.toMoneydanceDateInt()
                    val maxDateInt = (args["max_date"] as? String)?.ifBlank { null }?.toMoneydanceDateInt()
                    val result = accountRepository.listTags(minDateInt = minDateInt, maxDateInt = maxDateInt)
                    McpSchema.CallToolResult
                        .builder()
                        .structuredContent(result)
                        .build()
                } catch (e: Exception) {
                    McpSchema.CallToolResult
                        .builder()
                        .addTextContent(e.message ?: "Failed to list tags")
                        .isError(true)
                        .build()
                }
            }.build()
    }
}
