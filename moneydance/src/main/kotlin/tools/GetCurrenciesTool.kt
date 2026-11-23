package com.moneydance.modules.features.moneylens.tools

import com.fasterxml.jackson.databind.ObjectMapper
import com.moneydance.modules.features.moneylens.AccountRepository
import com.moneydance.modules.features.moneylens.toMoneydanceDateInt
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification
import io.modelcontextprotocol.spec.McpSchema

class GetCurrenciesTool(
    private val accountRepository: AccountRepository,
    objectMapper: ObjectMapper,
) {
    private val inputSchema = SchemaLoader.loadInputSchema(objectMapper, "get-currencies-request.schema.json")
    private val outputSchema = SchemaLoader.loadOutputSchema(objectMapper, "get-currencies-response.schema.json")

    val spec: SyncToolSpecification by lazy {
        SyncToolSpecification
            .builder()
            .tool(
                McpSchema.Tool
                    .builder()
                    .name("get_currencies")
                    .inputSchema(inputSchema)
                    .outputSchema(outputSchema)
                    .description(
                        "Lists available currencies and their exchange rates relative to the book's base currency.",
                    ).build(),
            ).callHandler { _, request ->
                try {
                    val args = request.arguments() ?: emptyMap()
                    val asOfDateInt = (args["as_of_date"] as? String)?.ifBlank { null }?.toMoneydanceDateInt()
                    val result = accountRepository.getCurrencies(asOfDateInt = asOfDateInt)
                    McpSchema.CallToolResult
                        .builder()
                        .structuredContent(result)
                        .build()
                } catch (e: Exception) {
                    McpSchema.CallToolResult
                        .builder()
                        .addTextContent(e.message ?: "Failed to list currencies")
                        .isError(true)
                        .build()
                }
            }.build()
    }
}
