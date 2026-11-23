package com.moneydance.modules.features.moneylens.resources

import com.fasterxml.jackson.databind.ObjectMapper
import com.moneydance.modules.features.moneylens.AccountRepository
import io.modelcontextprotocol.server.McpServerFeatures.SyncResourceSpecification
import io.modelcontextprotocol.spec.McpSchema

class MoneydanceResources(
    private val accountRepository: AccountRepository,
    private val objectMapper: ObjectMapper,
) {
    val specifications: List<SyncResourceSpecification> by lazy {
        listOf(
            accountHierarchySpec(),
            categoryHierarchySpec(),
            securityMasterSpec(),
        )
    }

    private fun accountHierarchySpec(): SyncResourceSpecification {
        val uri = "mcp://moneydance/accounts/hierarchy"
        val resource =
            McpSchema.Resource
                .builder()
                .uri(uri)
                .name("Account Hierarchy")
                .description("A hierarchical tree of all accounts including bank, investment, credit card, asset, and loan accounts.")
                .mimeType(JSON_MIME_TYPE)
                .build()

        return SyncResourceSpecification(resource) { _, _ ->
            val hierarchy = accountRepository.getAccountHierarchy() ?: emptyMap<String, Any>()
            val json = objectMapper.writeValueAsString(hierarchy)
            McpSchema.ReadResourceResult(
                listOf(McpSchema.TextResourceContents(uri, JSON_MIME_TYPE, json)),
            )
        }
    }

    private fun categoryHierarchySpec(): SyncResourceSpecification {
        val uri = "mcp://moneydance/categories/full"
        val resource =
            McpSchema.Resource
                .builder()
                .uri(uri)
                .name("Category List")
                .description("A hierarchical tree of all income and expense categories.")
                .mimeType(JSON_MIME_TYPE)
                .build()

        return SyncResourceSpecification(resource) { _, _ ->
            val categories = accountRepository.getCategoryHierarchy()
            val json = objectMapper.writeValueAsString(mapOf("categories" to categories))
            McpSchema.ReadResourceResult(
                listOf(McpSchema.TextResourceContents(uri, JSON_MIME_TYPE, json)),
            )
        }
    }

    private fun securityMasterSpec(): SyncResourceSpecification {
        val uri = "mcp://moneydance/securities/master"
        val resource =
            McpSchema.Resource
                .builder()
                .uri(uri)
                .name("Security Master")
                .description("A complete list of all securities with IDs, tickers, names, and current prices.")
                .mimeType(JSON_MIME_TYPE)
                .build()

        return SyncResourceSpecification(resource) { _, _ ->
            val securities = accountRepository.getSecurityMaster()
            val json = objectMapper.writeValueAsString(mapOf("securities" to securities))
            McpSchema.ReadResourceResult(
                listOf(McpSchema.TextResourceContents(uri, JSON_MIME_TYPE, json)),
            )
        }
    }

    companion object {
        private const val JSON_MIME_TYPE = "application/json"
    }
}
