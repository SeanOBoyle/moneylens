package com.moneydance.modules.features.moneylens.tools

import com.fasterxml.jackson.databind.ObjectMapper
import com.moneydance.modules.features.moneylens.AccountFilter
import com.moneydance.modules.features.moneylens.AccountModel
import com.moneydance.modules.features.moneylens.toMoneydanceDateInt
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification
import io.modelcontextprotocol.spec.McpSchema

internal fun accountListSpec(
    toolName: String,
    description: String,
    requestSchemaFile: String,
    responseSchemaFile: String,
    responseKey: String,
    objectMapper: ObjectMapper,
    listFn: (AccountFilter) -> List<AccountModel>,
): SyncToolSpecification {
    val inputSchema = SchemaLoader.loadInputSchema(objectMapper, requestSchemaFile)
    val outputSchema = SchemaLoader.loadOutputSchema(objectMapper, responseSchemaFile)

    return SyncToolSpecification
        .builder()
        .tool(
            McpSchema.Tool
                .builder()
                .name(toolName)
                .inputSchema(inputSchema)
                .outputSchema(outputSchema)
                .description(description)
                .build(),
        ).callHandler { _, request ->
            val args = request.arguments()
            val asOfDate = args?.get("as_of_date") as? String
            val filter =
                AccountFilter(
                    types =
                        (args?.get("type") as? List<*>)
                            ?.filterIsInstance<String>()
                            ?.toSet(),
                    name = args?.get("name") as? String,
                    id = args?.get("id") as? String,
                    limit = (args?.get("limit") as? Number)?.toInt(),
                    asOfDateInt = asOfDate?.toMoneydanceDateInt(),
                    clearedOnly = (args?.get("cleared_only") as? Boolean) ?: false,
                    includeInactive = (args?.get("include_inactive") as? Boolean) ?: true,
                    includeHidden = (args?.get("include_hidden") as? Boolean) ?: true,
                    includeBalances = (args?.get("include_balances") as? Boolean) ?: true,
                )

            val results = listFn(filter)
            McpSchema.CallToolResult
                .builder()
                .structuredContent(mapOf(responseKey to results))
                .build()
        }.build()
}
