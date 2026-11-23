package com.moneydance.modules.features.moneylens.tools

import com.fasterxml.jackson.databind.ObjectMapper
import com.moneydance.modules.features.moneylens.AccountRepository
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification
import io.modelcontextprotocol.spec.McpSchema

class GetSecurityPerformanceTool(
    private val accountRepository: AccountRepository,
    objectMapper: ObjectMapper,
) {
    private val inputSchema =
        SchemaLoader.loadInputSchema(objectMapper, "get-security-performance-request.schema.json")
    private val outputSchema =
        SchemaLoader.loadOutputSchema(objectMapper, "get-security-performance-response.schema.json")

    val spec: SyncToolSpecification by lazy {
        SyncToolSpecification
            .builder()
            .tool(
                McpSchema.Tool
                    .builder()
                    .name("get_security_performance")
                    .inputSchema(inputSchema)
                    .outputSchema(outputSchema)
                    .description(
                        "Deep-dive analysis of a security's performance including total shares, " +
                            "current market value, cost basis, unrealized gain/loss, simple ROI, and transaction history.",
                    ).build(),
            ).callHandler { _, request ->
                try {
                    val args = request.arguments() ?: emptyMap()
                    val ticker = (args["ticker"] as? String)?.ifBlank { null }
                    val securityId = (args["security_id"] as? String)?.ifBlank { null }
                    val accountId = (args["account_id"] as? String)?.ifBlank { null }

                    val result =
                        accountRepository.getSecurityPerformance(
                            ticker = ticker,
                            securityId = securityId,
                            accountId = accountId,
                        )
                    McpSchema.CallToolResult
                        .builder()
                        .structuredContent(result)
                        .build()
                } catch (e: Exception) {
                    McpSchema.CallToolResult
                        .builder()
                        .addTextContent(e.message ?: "Failed to calculate security performance")
                        .isError(true)
                        .build()
                }
            }.build()
    }
}
