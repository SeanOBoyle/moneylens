package com.moneydance.modules.features.moneylens.tools

import com.fasterxml.jackson.databind.ObjectMapper
import com.moneydance.modules.features.moneylens.AccountRepository
import com.moneydance.modules.features.moneylens.toLocalDate
import com.moneydance.modules.features.moneylens.toMoneydanceDateInt
import com.moneydance.modules.features.moneylens.todayDateInt
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification
import io.modelcontextprotocol.spec.McpSchema
import java.time.LocalDate

class GetInvestmentIncomeTool(
    private val accountRepository: AccountRepository,
    objectMapper: ObjectMapper,
) {
    private val inputSchema = SchemaLoader.loadInputSchema(objectMapper, "get-investment-income-request.schema.json")
    private val outputSchema = SchemaLoader.loadOutputSchema(objectMapper, "get-investment-income-response.schema.json")

    val spec: SyncToolSpecification by lazy {
        SyncToolSpecification
            .builder()
            .tool(
                McpSchema.Tool
                    .builder()
                    .name("get_investment_income")
                    .inputSchema(inputSchema)
                    .outputSchema(outputSchema)
                    .description(
                        "Summarizes investment cash dividends, reinvested dividends, interest/miscellaneous investment " +
                            "income, investment fees, and realized short-term and long-term capital gains by period, " +
                            "account, and security. Useful for retirement portfolio yield and tax-bracket planning.",
                    ).build(),
            ).callHandler { _, request ->
                try {
                    val args = request.arguments() ?: emptyMap()
                    val endDateInt = (args["end_date"] as? String)?.ifBlank { null }?.toMoneydanceDateInt() ?: todayDateInt()
                    val startDateInt =
                        (args["start_date"] as? String)?.ifBlank { null }?.toMoneydanceDateInt()
                            ?: LocalDate.of(endDateInt.toLocalDate().year, 1, 1).toMoneydanceDateInt()
                    val granularity = (args["granularity"] as? String)?.ifBlank { null } ?: "year"
                    val accountIds =
                        (args["account_ids"] as? List<*>)
                            ?.mapNotNull { (it as? String)?.trim()?.ifEmpty { null } }
                            ?.toSet()
                            ?.ifEmpty { null }
                    val includeRealizedGains = (args["include_realized_gains"] as? Boolean) ?: true
                    val includeTransactions = (args["include_transactions"] as? Boolean) ?: false

                    val result =
                        accountRepository.getInvestmentIncome(
                            startDateInt = startDateInt,
                            endDateInt = endDateInt,
                            granularity = granularity,
                            accountIds = accountIds,
                            includeRealizedGains = includeRealizedGains,
                            includeTransactions = includeTransactions,
                        )
                    McpSchema.CallToolResult
                        .builder()
                        .structuredContent(result)
                        .build()
                } catch (e: Exception) {
                    McpSchema.CallToolResult
                        .builder()
                        .addTextContent(e.message ?: "Failed to compute investment income")
                        .isError(true)
                        .build()
                }
            }.build()
    }
}
