package com.moneydance.modules.features.moneylens.tools

import com.fasterxml.jackson.databind.ObjectMapper
import com.moneydance.modules.features.moneylens.AccountRepository
import com.moneydance.modules.features.moneylens.toMoneydanceDateInt
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification
import io.modelcontextprotocol.spec.McpSchema

class GetInvestmentsTool(
    private val accountRepository: AccountRepository,
    objectMapper: ObjectMapper,
) {
    private val inputSchema = SchemaLoader.loadInputSchema(objectMapper, "get-investments-request.schema.json")
    private val outputSchema = SchemaLoader.loadOutputSchema(objectMapper, "get-investments-response.schema.json")

    val spec: SyncToolSpecification by lazy {
        SyncToolSpecification
            .builder()
            .tool(
                McpSchema.Tool
                    .builder()
                    .name("get_investments")
                    .inputSchema(inputSchema)
                    .outputSchema(outputSchema)
                    .description(
                        "Lists securities held within investment accounts with their share quantities, " +
                            "prices, and current or historical market values in the base currency.",
                    ).build(),
            ).callHandler { _, request ->
                try {
                    val args = request.arguments() ?: emptyMap()
                    val asOfDateInt = (args["as_of_date"] as? String)?.ifBlank { null }?.toMoneydanceDateInt()
                    val accountId = (args["account_id"] as? String)?.ifBlank { null }
                    val includeZeroBalance = (args["include_zero_balance"] as? Boolean) ?: false

                    val result =
                        accountRepository.getInvestments(
                            asOfDateInt = asOfDateInt,
                            accountId = accountId,
                            includeZeroBalance = includeZeroBalance,
                        )
                    McpSchema.CallToolResult
                        .builder()
                        .structuredContent(result)
                        .build()
                } catch (e: Exception) {
                    McpSchema.CallToolResult
                        .builder()
                        .addTextContent(e.message ?: "Failed to retrieve investments")
                        .isError(true)
                        .build()
                }
            }.build()
    }
}
