package com.moneydance.modules.features.moneylens.tools

import com.fasterxml.jackson.databind.ObjectMapper
import com.moneydance.modules.features.moneylens.AccountRepository
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification

class ListAccountsTool(
    accountRepository: AccountRepository,
    objectMapper: ObjectMapper,
) {
    val spec: SyncToolSpecification =
        accountListSpec(
            toolName = "list_accounts",
            description =
                "Lists accounts (bank, credit card, investment, loan, asset, liability, security) " +
                    "in the open Moneydance file, including current or historical balances, " +
                    "status, and account metadata (ticker, account number, notes, interest rate).",
            requestSchemaFile = "list-accounts-request.schema.json",
            responseSchemaFile = "list-accounts-response.schema.json",
            responseKey = "accounts",
            objectMapper = objectMapper,
            listFn = accountRepository::listAccounts,
        )
}
