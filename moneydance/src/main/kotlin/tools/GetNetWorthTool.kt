package com.moneydance.modules.features.moneylens.tools

import com.fasterxml.jackson.databind.ObjectMapper
import com.moneydance.modules.features.moneylens.AccountRepository
import com.moneydance.modules.features.moneylens.toMoneydanceDateInt
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification
import io.modelcontextprotocol.spec.McpSchema

class GetNetWorthTool(
    private val accountRepository: AccountRepository,
    objectMapper: ObjectMapper,
) {
    private val inputSchema = SchemaLoader.loadInputSchema(objectMapper, "get-net-worth-request.schema.json")
    private val outputSchema = SchemaLoader.loadOutputSchema(objectMapper, "get-net-worth-response.schema.json")

    val spec: SyncToolSpecification by lazy {
        SyncToolSpecification
            .builder()
            .tool(
                McpSchema.Tool
                    .builder()
                    .name("get_net_worth")
                    .inputSchema(inputSchema)
                    .outputSchema(outputSchema)
                    .description(
                        "Calculates aggregate net worth using Moneydance's internal calculation engine. " +
                            "Returns the overall net worth total as of a given date in the book's base currency.",
                    ).build(),
            ).callHandler { _, request ->
                try {
                    val args = request.arguments() ?: emptyMap()
                    val asOfDateInt = (args["as_of_date"] as? String)?.ifBlank { null }?.toMoneydanceDateInt()
                    val balanceType = (args["balance_type"] as? String) ?: "current"
                    val ignoreNetWorthFlags = (args["ignore_net_worth_flags"] as? Boolean) ?: false
                    val excludeChildren = (args["exclude_children_of_excluded_parents"] as? Boolean) ?: true

                    val result =
                        accountRepository.getNetWorth(
                            asOfDateInt = asOfDateInt,
                            balanceType = balanceType,
                            ignoreNetWorthFlags = ignoreNetWorthFlags,
                            excludeChildrenOfExcludedParents = excludeChildren,
                        )
                    McpSchema.CallToolResult
                        .builder()
                        .structuredContent(result)
                        .build()
                } catch (e: Exception) {
                    McpSchema.CallToolResult
                        .builder()
                        .addTextContent(e.message ?: "Failed to calculate net worth")
                        .isError(true)
                        .build()
                }
            }.build()
    }
}
