package com.moneydance.modules.features.moneylens.tools

import com.fasterxml.jackson.databind.ObjectMapper
import com.moneydance.modules.features.moneylens.AccountRepository
import com.moneydance.modules.features.moneylens.toMoneydanceDateInt
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification
import io.modelcontextprotocol.spec.McpSchema

class GetSecurityPricesTool(
    private val accountRepository: AccountRepository,
    objectMapper: ObjectMapper,
) {
    private val inputSchema = SchemaLoader.loadInputSchema(objectMapper, "get-security-prices-request.schema.json")
    private val outputSchema = SchemaLoader.loadOutputSchema(objectMapper, "get-security-prices-response.schema.json")

    val spec: SyncToolSpecification by lazy {
        SyncToolSpecification
            .builder()
            .tool(
                McpSchema.Tool
                    .builder()
                    .name("get_security_prices")
                    .inputSchema(inputSchema)
                    .outputSchema(outputSchema)
                    .description(
                        "Retrieves historical price snapshots for a security within a date range " +
                            "to enable performance and trend analysis.",
                    ).build(),
            ).callHandler { _, request ->
                try {
                    val args = request.arguments() ?: emptyMap()
                    val ticker = (args["ticker"] as? String)?.ifBlank { null }
                    val securityId = (args["security_id"] as? String)?.ifBlank { null }
                    val startDate =
                        (args["start_date"] as? String)?.ifBlank { null }
                            ?: throw IllegalArgumentException("start_date is required")
                    val endDate =
                        (args["end_date"] as? String)?.ifBlank { null }
                            ?: throw IllegalArgumentException("end_date is required")

                    val result =
                        accountRepository.getSecurityPrices(
                            ticker = ticker,
                            securityId = securityId,
                            startDateInt = startDate.toMoneydanceDateInt(),
                            endDateInt = endDate.toMoneydanceDateInt(),
                        )
                    McpSchema.CallToolResult
                        .builder()
                        .structuredContent(result)
                        .build()
                } catch (e: Exception) {
                    McpSchema.CallToolResult
                        .builder()
                        .addTextContent(e.message ?: "Failed to retrieve security prices")
                        .isError(true)
                        .build()
                }
            }.build()
    }
}
