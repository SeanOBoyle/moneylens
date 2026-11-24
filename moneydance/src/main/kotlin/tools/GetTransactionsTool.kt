package com.moneydance.modules.features.moneylens.tools

import com.fasterxml.jackson.databind.ObjectMapper
import com.moneydance.modules.features.moneylens.AccountRepository
import com.moneydance.modules.features.moneylens.toMoneydanceDateInt
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification
import io.modelcontextprotocol.spec.McpSchema
import java.time.LocalDate
import java.time.format.DateTimeFormatter

class GetTransactionsTool(
    private val accountRepository: AccountRepository,
    objectMapper: ObjectMapper,
) {
    private val inputSchema = SchemaLoader.loadInputSchema(objectMapper, "get-transactions-request.schema.json")
    private val outputSchema = SchemaLoader.loadOutputSchema(objectMapper, "get-transactions-response.schema.json")

    val spec: SyncToolSpecification by lazy {
        SyncToolSpecification
            .builder()
            .tool(
                McpSchema.Tool
                    .builder()
                    .name("get_transactions")
                    .inputSchema(inputSchema)
                    .outputSchema(outputSchema)
                    .description(
                        "Returns transactions for a specific account or across all accounts, with " +
                            "optional date range, category, description, sub-account, tag, and confirmation filtering.",
                    ).build(),
            ).callHandler { _, request ->
                val args = request.arguments() ?: emptyMap()
                val accountId = (args["account_id"] as? String)?.ifBlank { null }
                val includeSubaccounts = (args["include_subaccounts"] as? Boolean) ?: false
                val categoryId = (args["category_id"] as? String)?.ifBlank { null }
                val minDate = args["min_date"] as? String
                val maxDate = args["max_date"] as? String
                val description = args["description"] as? String
                val isUnconfirmed = args["is_unconfirmed"] as? Boolean
                val includeTags =
                    (args["include_tags"] as? List<*>)
                        ?.mapNotNull { (it as? String)?.trim()?.ifEmpty { null } }
                        ?.toSet()
                        ?.ifEmpty { null }
                val excludeTags =
                    (args["exclude_tags"] as? List<*>)
                        ?.mapNotNull { (it as? String)?.trim()?.ifEmpty { null } }
                        ?.toSet()
                        ?.ifEmpty { null }
                val limit = (args["limit"] as? Number)?.toInt()

                val afterDateInt =
                    minDate?.toMoneydanceDateInt()
                        ?: LocalDate
                            .now()
                            .minusDays(30)
                            .format(DateTimeFormatter.ofPattern("yyyyMMdd"))
                            .toInt()
                val beforeDateInt = maxDate?.toMoneydanceDateInt()

                val transactions =
                    accountRepository.getTransactions(
                        accountId = accountId,
                        afterDateInt = afterDateInt,
                        beforeDateInt = beforeDateInt,
                        description = description,
                        isUnconfirmed = isUnconfirmed,
                        categoryId = categoryId,
                        includeSubaccounts = includeSubaccounts,
                        includeTags = includeTags,
                        excludeTags = excludeTags,
                        limit = limit,
                    )

                McpSchema.CallToolResult
                    .builder()
                    .structuredContent(mapOf("transactions" to transactions))
                    .build()
            }.build()
    }
}
