package com.moneydance.modules.features.moneylens.tools

import com.fasterxml.jackson.databind.ObjectMapper
import com.moneydance.modules.features.moneylens.AccountRepository
import com.moneydance.modules.features.moneylens.toLocalDate
import com.moneydance.modules.features.moneylens.toMoneydanceDateInt
import com.moneydance.modules.features.moneylens.todayDateInt
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification
import io.modelcontextprotocol.spec.McpSchema

class GetNetWorthHistoryTool(
    private val accountRepository: AccountRepository,
    objectMapper: ObjectMapper,
) {
    private val inputSchema = SchemaLoader.loadInputSchema(objectMapper, "get-net-worth-history-request.schema.json")
    private val outputSchema = SchemaLoader.loadOutputSchema(objectMapper, "get-net-worth-history-response.schema.json")

    val spec: SyncToolSpecification by lazy {
        SyncToolSpecification
            .builder()
            .tool(
                McpSchema.Tool
                    .builder()
                    .name("get_net_worth_history")
                    .inputSchema(inputSchema)
                    .outputSchema(outputSchema)
                    .description(
                        "Calculates historical net worth, assets, liabilities, and account-type breakdowns across " +
                            "multiple dates (weekly, monthly, quarterly, or yearly) in a single call. Optionally includes " +
                            "per-account balance time series for tracking cash runway and portfolio trajectory.",
                    ).build(),
            ).callHandler { _, request ->
                try {
                    val args = request.arguments() ?: emptyMap()
                    val endDateInt = (args["end_date"] as? String)?.ifBlank { null }?.toMoneydanceDateInt() ?: todayDateInt()
                    val startDateInt =
                        (args["start_date"] as? String)?.ifBlank { null }?.toMoneydanceDateInt()
                            ?: endDateInt.toLocalDate().minusMonths(12).toMoneydanceDateInt()
                    val interval = (args["interval"] as? String)?.ifBlank { null } ?: "month"
                    val accountIds =
                        (args["account_ids"] as? List<*>)
                            ?.mapNotNull { (it as? String)?.trim()?.ifEmpty { null } }
                            ?.toSet()
                            ?.ifEmpty { null }
                    val includeAccounts = (args["include_accounts"] as? Boolean) ?: false
                    val clearedOnly = (args["cleared_only"] as? Boolean) ?: false
                    val ignoreNetWorthFlags = (args["ignore_net_worth_flags"] as? Boolean) ?: false
                    val excludeChildren = (args["exclude_children_of_excluded_parents"] as? Boolean) ?: true

                    val result =
                        accountRepository.getNetWorthHistory(
                            startDateInt = startDateInt,
                            endDateInt = endDateInt,
                            interval = interval,
                            accountIds = accountIds,
                            includeAccounts = includeAccounts,
                            clearedOnly = clearedOnly,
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
                        .addTextContent(e.message ?: "Failed to compute net worth history")
                        .isError(true)
                        .build()
                }
            }.build()
    }
}
