package com.moneydance.modules.features.moneylens.tools

import com.fasterxml.jackson.databind.ObjectMapper
import com.moneydance.modules.features.moneylens.AccountRepository
import com.moneydance.modules.features.moneylens.toLocalDate
import com.moneydance.modules.features.moneylens.toMoneydanceDateInt
import com.moneydance.modules.features.moneylens.todayDateInt
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification
import io.modelcontextprotocol.spec.McpSchema

class GetRemindersTool(
    private val accountRepository: AccountRepository,
    objectMapper: ObjectMapper,
) {
    private val inputSchema = SchemaLoader.loadInputSchema(objectMapper, "get-reminders-request.schema.json")
    private val outputSchema = SchemaLoader.loadOutputSchema(objectMapper, "get-reminders-response.schema.json")

    val spec: SyncToolSpecification by lazy {
        SyncToolSpecification
            .builder()
            .tool(
                McpSchema.Tool
                    .builder()
                    .name("get_reminders")
                    .inputSchema(inputSchema)
                    .outputSchema(outputSchema)
                    .description(
                        "Returns scheduled/recurring Moneydance reminders (bills, subscriptions, property taxes, " +
                            "pensions, Social Security, recurring transfers) along with upcoming due dates and " +
                            "projected cash-flow totals by category over the forecast window.",
                    ).build(),
            ).callHandler { _, request ->
                try {
                    val args = request.arguments() ?: emptyMap()
                    val startDateInt = (args["start_date"] as? String)?.ifBlank { null }?.toMoneydanceDateInt() ?: todayDateInt()
                    val endDateInt =
                        (args["end_date"] as? String)?.ifBlank { null }?.toMoneydanceDateInt()
                            ?: startDateInt.toLocalDate().plusMonths(12).minusDays(1).toMoneydanceDateInt()
                    val includeNotes = (args["include_notes"] as? Boolean) ?: false
                    val includeExpired = (args["include_expired"] as? Boolean) ?: false
                    val accountId = (args["account_id"] as? String)?.ifBlank { null }

                    val result =
                        accountRepository.getReminders(
                            startDateInt = startDateInt,
                            endDateInt = endDateInt,
                            includeNotes = includeNotes,
                            includeExpired = includeExpired,
                            accountId = accountId,
                        )
                    McpSchema.CallToolResult
                        .builder()
                        .structuredContent(result)
                        .build()
                } catch (e: Exception) {
                    McpSchema.CallToolResult
                        .builder()
                        .addTextContent(e.message ?: "Failed to retrieve reminders")
                        .isError(true)
                        .build()
                }
            }.build()
    }
}
