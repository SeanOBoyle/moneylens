package com.moneydance.modules.features.moneylens.tools

import com.fasterxml.jackson.databind.ObjectMapper
import com.moneydance.modules.features.moneylens.AccountRepository
import com.moneydance.modules.features.moneylens.toLocalDate
import com.moneydance.modules.features.moneylens.toMoneydanceDateInt
import com.moneydance.modules.features.moneylens.todayDateInt
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification
import io.modelcontextprotocol.spec.McpSchema

class GetSpendingTrendsTool(
    private val accountRepository: AccountRepository,
    objectMapper: ObjectMapper,
) {
    private val inputSchema = SchemaLoader.loadInputSchema(objectMapper, "get-spending-trends-request.schema.json")
    private val outputSchema = SchemaLoader.loadOutputSchema(objectMapper, "get-spending-trends-response.schema.json")

    val spec: SyncToolSpecification by lazy {
        SyncToolSpecification
            .builder()
            .tool(
                McpSchema.Tool
                    .builder()
                    .name("get_spending_trends")
                    .inputSchema(inputSchema)
                    .outputSchema(outputSchema)
                    .description(
                        "Aggregates historical income and expenses server-side by category (with optional parent rollup) " +
                            "grouped by month, quarter, year, or total. Returns exact base-currency totals, monthly averages, " +
                            "period min/max, and year-over-year comparisons; supports tag include/exclude filtering to isolate " +
                            "baseline retirement spending from one-off costs.",
                    ).build(),
            ).callHandler { _, request ->
                try {
                    val args = request.arguments() ?: emptyMap()
                    val endDateInt = (args["end_date"] as? String)?.ifBlank { null }?.toMoneydanceDateInt() ?: todayDateInt()
                    val startDateInt =
                        (args["start_date"] as? String)?.ifBlank { null }?.toMoneydanceDateInt()
                            ?: endDateInt.toLocalDate().minusMonths(12).plusDays(1).toMoneydanceDateInt()
                    val granularity = (args["granularity"] as? String)?.ifBlank { null } ?: "month"
                    val type = (args["type"] as? String)?.ifBlank { null } ?: "all"
                    val categoryIds = parseStringSet(args["category_ids"])
                    val accountIds = parseStringSet(args["account_ids"])
                    val includeTags = parseStringSet(args["include_tags"])
                    val excludeTags = parseStringSet(args["exclude_tags"])
                    val rollupDepth = (args["rollup_depth"] as? Number)?.toInt()
                    val includeUnconfirmed = (args["include_unconfirmed"] as? Boolean) ?: true
                    val useTaxDate = (args["use_tax_date"] as? Boolean) ?: false
                    val topNCategories = (args["top_n_categories"] as? Number)?.toInt()

                    val result =
                        accountRepository.getSpendingTrends(
                            startDateInt = startDateInt,
                            endDateInt = endDateInt,
                            granularity = granularity,
                            type = type,
                            categoryIds = categoryIds,
                            accountIds = accountIds,
                            includeTags = includeTags,
                            excludeTags = excludeTags,
                            rollupDepth = rollupDepth,
                            includeUnconfirmed = includeUnconfirmed,
                            useTaxDate = useTaxDate,
                            topNCategories = topNCategories,
                        )
                    McpSchema.CallToolResult
                        .builder()
                        .structuredContent(result)
                        .build()
                } catch (e: Exception) {
                    McpSchema.CallToolResult
                        .builder()
                        .addTextContent(e.message ?: "Failed to compute spending trends")
                        .isError(true)
                        .build()
                }
            }.build()
    }

    private fun parseStringSet(raw: Any?): Set<String>? =
        (raw as? List<*>)
            ?.mapNotNull { (it as? String)?.trim()?.ifEmpty { null } }
            ?.toSet()
            ?.ifEmpty { null }
}
