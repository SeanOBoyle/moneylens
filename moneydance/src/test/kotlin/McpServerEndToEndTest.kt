package com.moneydance.modules.features.moneylens

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.infinitekind.moneydance.model.Account
import com.infinitekind.moneydance.model.AccountBook
import com.infinitekind.moneydance.model.CurrencyType
import com.infinitekind.moneydance.model.ParentTxn
import com.infinitekind.moneydance.model.SplitTxn
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

fun main() {
    testEndToEndMcpServer()
    testNullBookHandling()
    val hasFullRuntime =
        try {
            Class.forName("com.infinitekind.tiksync.SyncableDoc")
            true
        } catch (_: ClassNotFoundException) {
            false
        }
    if (hasFullRuntime) {
        testMoneydanceRepositoryWithFakeBook()
        println("ALL TESTS PASSED (including full Moneydance runtime tests)")
    } else {
        println("ALL HERMETIC TESTS PASSED")
    }
}

private fun testNullBookHandling() {
    val repo =
        MoneydanceAccountRepository(
            accountBookSupplier = { null },
            moneydanceVersionSupplier = { "2024.4" },
            moneydanceBuildSupplier = { "5253" },
        )
    val ping = repo.ping("0.2.0")
    check(ping.status == "pong")
    check(ping.dataFile == "none")
    check(ping.baseCurrency == null)
    check(repo.listAccounts().isEmpty())
    check(repo.listCategories().isEmpty())
    check(repo.getTransactions(accountId = null, afterDateInt = 20260101).isEmpty())
    check(repo.getAccountHierarchy() == null)
    check(repo.getCategoryHierarchy().isEmpty())
    check(repo.getSecurityMaster().isEmpty())
}

private fun testEndToEndMcpServer() {
    val port = ServerSocket(0).use { it.localPort }
    val fakeRepo = FakeAccountRepository()
    val server = McpServer(fakeRepo, port = port)
    server.start()

    try {
        val client = HttpClient.newHttpClient()
        val mapper = ObjectMapper()
        val endpoint = URI.create("http://127.0.0.1:$port/mcp")
        var sessionId: String? = null
        var nextId = 1

        fun sendRpc(
            method: String,
            params: Map<String, Any?> = emptyMap(),
            isNotification: Boolean = false,
        ): JsonNode? {
            val payload =
                mutableMapOf<String, Any?>(
                    "jsonrpc" to "2.0",
                    "method" to method,
                    "params" to params,
                )
            if (!isNotification) {
                payload["id"] = nextId++
            }
            val builder =
                HttpRequest
                    .newBuilder(endpoint)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json, text/event-stream")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(payload)))
            sessionId?.let { builder.header("Mcp-Session-Id", it) }

            val response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
            response.headers().firstValue("Mcp-Session-Id").ifPresent { sessionId = it }
            if (isNotification) {
                check(response.statusCode() in 200..299) {
                    "Notification $method failed with HTTP ${response.statusCode()}: ${response.body()}"
                }
                return null
            }

            check(response.statusCode() == 200) {
                "RPC $method failed with HTTP ${response.statusCode()}: ${response.body()}"
            }

            val body = response.body().trim()
            val jsonText =
                if (body.startsWith("data:") || body.contains("\ndata:")) {
                    body
                        .lines()
                        .filter { it.startsWith("data:") }
                        .map { it.removePrefix("data:").trim() }
                        .last { it.isNotEmpty() }
                } else {
                    body
                }
            val node = mapper.readTree(jsonText)
            check(!node.has("error") || node.get("error").isNull) {
                "RPC $method returned JSON-RPC error: $node"
            }
            return node
        }

        // 1. Initialize MCP session
        val initRes =
            sendRpc(
                "initialize",
                mapOf(
                    "protocolVersion" to "2025-03-26",
                    "capabilities" to emptyMap<String, Any>(),
                    "clientInfo" to mapOf("name" to "test-client", "version" to "1.0.0"),
                ),
            )!!
        check(initRes["result"]["serverInfo"]["name"].asText() == "moneylens")
        check(initRes["result"]["serverInfo"]["version"].asText() == McpServer.SERVER_VERSION)
        sendRpc("notifications/initialized", isNotification = true)

        // 2. Verify all 11 tools are listed
        val toolsRes = sendRpc("tools/list")!!
        val toolNames = toolsRes["result"]["tools"].map { it["name"].asText() }.toSet()
        val expectedTools =
            setOf(
                "hello",
                "ping",
                "list_accounts",
                "list_categories",
                "get_transactions",
                "create_transactions",
                "get_net_worth",
                "get_currencies",
                "get_investments",
                "get_security_prices",
                "get_security_performance",
            )
        check(toolNames == expectedTools) {
            "Expected tools $expectedTools, got $toolNames"
        }

        fun callTool(
            name: String,
            arguments: Map<String, Any?> = emptyMap(),
            expectError: Boolean = false,
        ): JsonNode {
            val res = sendRpc("tools/call", mapOf("name" to name, "arguments" to arguments))!!
            val result = res["result"]
            val isError = result.path("isError").asBoolean(false)
            check(isError == expectError) {
                "Tool $name expected isError=$expectError but got $result"
            }
            return result
        }

        // 3. Call every tool and check structured outputs
        val hello = callTool("hello")
        check(hello["content"][0]["text"].asText() == "Hello from Money Lens!")

        val ping = callTool("ping")
        check(ping["structuredContent"]["status"].asText() == "pong")
        check(ping["structuredContent"]["data_file"].asText() == "Test Ledger")
        check(ping["structuredContent"]["base_currency"].asText() == "USD")

        val accounts =
            callTool(
                "list_accounts",
                mapOf(
                    "as_of_date" to "2026-11-22",
                    "cleared_only" to true,
                    "include_inactive" to false,
                    "include_hidden" to false,
                ),
            )
        check(accounts["structuredContent"]["accounts"].size() == 1)
        check(accounts["structuredContent"]["accounts"][0]["balance"].asDouble() == 1250.50)
        check(fakeRepo.lastAccountFilter?.asOfDateInt == 20261122)
        check(fakeRepo.lastAccountFilter?.clearedOnly == true)
        check(fakeRepo.lastAccountFilter?.includeInactive == false)
        check(fakeRepo.lastAccountFilter?.includeHidden == false)

        val categories = callTool("list_categories")
        check(categories["structuredContent"]["categories"].size() == 1)

        // Cross-account get_transactions (no account_id)
        val crossTxns =
            callTool(
                "get_transactions",
                mapOf("min_date" to "2026-11-01", "max_date" to "2026-11-22", "category_id" to "cat-1", "limit" to 10),
            )
        check(crossTxns["structuredContent"]["transactions"].size() == 1)
        check(fakeRepo.lastTxnAccountId == null)
        check(fakeRepo.lastTxnCategoryId == "cat-1")
        check(fakeRepo.lastTxnLimit == 10)

        val createRes =
            callTool(
                "create_transactions",
                mapOf(
                    "transactions" to
                        listOf(
                            mapOf(
                                "date" to "2026-11-22",
                                "description" to "Coffee",
                                "account_id" to "acct-1",
                                "amount" to -550,
                                "category_id" to "cat-1",
                            ),
                        ),
                ),
            )
        check(createRes["structuredContent"]["created_count"].asInt() == 1)
        check(fakeRepo.createdTransactions.size == 1)

        val netWorth =
            callTool(
                "get_net_worth",
                mapOf(
                    "as_of_date" to "2026-11-22",
                    "balance_type" to "normal",
                    "ignore_net_worth_flags" to true,
                    "exclude_children_of_excluded_parents" to false,
                ),
            )
        check(netWorth["structuredContent"]["net_worth"].asDouble() == 250000.75)
        check(netWorth["structuredContent"]["currency"].asText() == "USD")

        val currencies = callTool("get_currencies", mapOf("as_of_date" to "2026-11-22"))
        check(currencies["structuredContent"]["currencies"].size() == 2)

        val investments =
            callTool(
                "get_investments",
                mapOf("as_of_date" to "2026-11-22", "include_zero_balance" to false),
            )
        check(investments["structuredContent"]["total_value_base"].asDouble() == 15000.0)
        check(investments["structuredContent"]["investments"][0]["ticker"].asText() == "VTI")

        val prices =
            callTool(
                "get_security_prices",
                mapOf("ticker" to "VTI", "start_date" to "2026-11-01", "end_date" to "2026-11-22"),
            )
        check(prices["structuredContent"]["prices"].size() == 2)
        check(prices["structuredContent"]["prices"][0]["price"].asDouble() == 300.0)

        // Error case: unknown security
        callTool(
            "get_security_prices",
            mapOf("ticker" to "MISSING", "start_date" to "2026-11-01", "end_date" to "2026-11-22"),
            expectError = true,
        )

        val perf = callTool("get_security_performance", mapOf("ticker" to "VTI"))
        check(perf["structuredContent"]["roi_percent"].asDouble() == 25.0)
        check(perf["structuredContent"]["transactions"].size() == 1)

        // 4. Verify all 3 MCP resources
        val resourcesRes = sendRpc("resources/list")!!
        val uris = resourcesRes["result"]["resources"].map { it["uri"].asText() }.toSet()
        val expectedUris =
            setOf(
                "mcp://moneydance/accounts/hierarchy",
                "mcp://moneydance/categories/full",
                "mcp://moneydance/securities/master",
            )
        check(uris == expectedUris) { "Expected resources $expectedUris, got $uris" }

        for (uri in expectedUris) {
            val readRes = sendRpc("resources/read", mapOf("uri" to uri))!!
            val text = readRes["result"]["contents"][0]["text"].asText()
            val parsed = mapper.readTree(text)
            check(parsed.isObject) { "Resource $uri did not return JSON object: $text" }
        }
    } finally {
        server.stop()
    }
}

private fun testMoneydanceRepositoryWithFakeBook() {
    val book = AccountBook.fakeAccountBook()
    val root = book.rootAccount
    val usd = book.currencies.baseType
    val subAccountsField = Account::class.java.getDeclaredField("subAccounts")
    subAccountsField.isAccessible = true
    @Suppress("UNCHECKED_CAST")
    val rootSubs = subAccountsField.get(root) as MutableList<Account>

    val objectsField = AccountBook::class.java.getDeclaredField("objectsByTypeAndID")
    objectsField.isAccessible = true
    @Suppress("UNCHECKED_CAST")
    val objectsMap = objectsField.get(book) as MutableMap<String, MutableMap<String, Any>>
    val acctMap = objectsMap.computeIfAbsent("acct") { mutableMapOf() }

    val checking = Account(book)
    checking.accountType = Account.AccountType.BANK
    checking.accountName = "Checking"
    checking.currencyType = usd
    checking.parentAccount = root
    checking.startBalance = 100000L // $1,000.00
    rootSubs.add(checking)
    acctMap[checking.uuid] = checking

    val groceries = Account(book)
    groceries.accountType = Account.AccountType.EXPENSE
    groceries.accountName = "Groceries"
    groceries.currencyType = usd
    groceries.parentAccount = root
    rootSubs.add(groceries)
    acctMap[groceries.uuid] = groceries

    val pTxn =
        ParentTxn.makeParentTxn(
            book,
            20261120,
            20261120,
            -1L,
            "",
            checking,
            "Organic Market",
            "Weekly groceries",
            -1L,
            ParentTxn.STATUS_CLEARED,
        )
    val sTxn =
        SplitTxn.makeSplitTxn(
            pTxn,
            4250L,
            4250L,
            1.0,
            groceries,
            "Produce",
            -1L,
            ParentTxn.STATUS_CLEARED,
        )
    pTxn.addSplit(sTxn)
    book.transactionSet.addNewTxn(pTxn)
    setAccountBalances(checking, 95750L)

    val repo =
        MoneydanceAccountRepository(
            accountBookSupplier = { book },
            moneydanceVersionSupplier = { "2024.4" },
            moneydanceBuildSupplier = { "5253" },
        )

    val ping = repo.ping("0.2.0")
    check(ping.status == "pong")
    check(ping.moneydanceBuild == "5253")
    check(ping.baseCurrency == usd.idString)

    val accounts = repo.listAccounts()
    val checkingModel =
        accounts.firstOrNull { it.name == "Checking" }
            ?: error("Checking not found in accounts: $accounts")
    check(checkingModel.balance == 957.50) { "Expected checking balance 957.50, got ${checkingModel.balance}" }
    check(checkingModel.balanceBase == 957.50)

    val allTxns = repo.getTransactions(accountId = null, afterDateInt = 20261101, beforeDateInt = 20261130)
    check(allTxns.size == 1) { "Expected 1 cross-account transaction, got ${allTxns.size}" }
    check(allTxns[0].description == "Organic Market")
    check(allTxns[0].accountName?.contains("Checking") == true) {
        "Expected accountName to contain Checking, got ${allTxns[0].accountName}"
    }
    check(allTxns[0].splits?.first()?.categoryName?.contains("Groceries") == true) {
        "Expected categoryName to contain Groceries, got ${allTxns[0].splits?.first()?.categoryName}"
    }

    val byCategory =
        repo.getTransactions(
            accountId = null,
            afterDateInt = 20261101,
            beforeDateInt = 20261130,
            categoryId = groceries.uuid,
        )
    check(byCategory.size == 1)

    // Verify NetWorthCalculator (Moneydance 2024+ engine) runs cleanly via reflection
    val netWorth = repo.getNetWorth()
    check(netWorth.currency == usd.idString)
    check(netWorth.netWorth == 957.50) { "Expected net worth 957.50, got ${netWorth.netWorth}" }

    val currencies = repo.getCurrencies()
    check(currencies.baseCurrency == usd.idString)
    check(currencies.currencies.any { it.isBase && it.code == usd.idString })

    val hierarchy = repo.getAccountHierarchy()
    check(hierarchy != null)
    check(hierarchy.children?.any { it.name == "Checking" } == true)
    check(hierarchy.children?.none { it.name == "Groceries" } == true)

    val categories = repo.getCategoryHierarchy()
    check(categories.any { it.name == "Groceries" })

    val vti = CurrencyType(book.currencies)
    vti.currencyType = CurrencyType.Type.SECURITY
    vti.idString = "VTI-ID"
    vti.name = "Vanguard Total Stock Market ETF"
    vti.tickerSymbol = "VTI"
    vti.decimalPlaces = 4
    vti.setRelativeRate(1.0 / 300.0)
    vti.setSnapshotInt(20261120, 1.0 / 300.0)
    book.currencies.addCurrencyType(vti)

    val securityMaster = repo.getSecurityMaster()
    check(securityMaster.any { it.ticker == "VTI" })

    val prices = repo.getSecurityPrices(ticker = "VTI", startDateInt = 20261101, endDateInt = 20261130)
    check(prices.prices.size == 1) { "Expected 1 price snapshot, got ${prices.prices}" }
    check(Math.abs(prices.prices[0].price - 300.0) < 0.01) { "Expected price ~300.0, got ${prices.prices[0].price}" }
}

private fun setAccountBalances(
    account: Account,
    balanceMinorUnits: Long,
) {
    val balancesField = Account::class.java.getDeclaredField("balances")
    balancesField.isAccessible = true
    val balancesClass = Class.forName("com.infinitekind.moneydance.model.Balances")
    val balancesObj = balancesClass.getDeclaredConstructor().newInstance()
    for (fieldName in listOf("balance", "currentBalance", "clearedBalance")) {
        val f = balancesClass.getDeclaredField(fieldName)
        f.isAccessible = true
        f.setLong(balancesObj, balanceMinorUnits)
    }
    balancesField.set(account, balancesObj)
}

private class FakeAccountRepository : AccountRepository {
    var lastAccountFilter: AccountFilter? = null
    var lastTxnAccountId: String? = "unset"
    var lastTxnCategoryId: String? = null
    var lastTxnLimit: Int? = null
    val createdTransactions = mutableListOf<TransactionModel>()

    override fun ping(serverVersion: String): PingModel =
        PingModel(
            status = "pong",
            moneydanceVersion = "2024.4",
            moneydanceBuild = "5253",
            dataFile = "Test Ledger",
            baseCurrency = "USD",
            serverVersion = serverVersion,
        )

    override fun listAccounts(filter: AccountFilter): List<AccountModel> {
        lastAccountFilter = filter
        return listOf(
            AccountModel(
                id = "acct-1",
                name = "Checking",
                fullName = "Checking",
                type = "bank",
                currencyCode = "USD",
                decimalPlaces = 2,
                parentId = null,
                inactive = false,
                hidden = false,
                balance = 1250.50,
                balanceBase = 1250.50,
                totalBalance = 1250.50,
                totalBalanceBase = 1250.50,
                baseCurrencyCode = "USD",
                asOfDate = "2026-11-22",
                clearedOnly = filter.clearedOnly,
            ),
        )
    }

    override fun listCategories(filter: AccountFilter): List<AccountModel> =
        listOf(
            AccountModel(
                id = "cat-1",
                name = "Groceries",
                fullName = "Groceries",
                type = "expense",
                currencyCode = "USD",
                decimalPlaces = 2,
                parentId = null,
                inactive = false,
            ),
        )

    override fun getTransactions(
        accountId: String?,
        afterDateInt: Int,
        beforeDateInt: Int?,
        description: String?,
        isUnconfirmed: Boolean?,
        categoryId: String?,
        includeSubaccounts: Boolean,
        limit: Int?,
    ): List<TransactionModel> {
        lastTxnAccountId = accountId
        lastTxnCategoryId = categoryId
        lastTxnLimit = limit
        return listOf(
            TransactionModel(
                id = "txn-1",
                date = "2026-11-21",
                taxDate = null,
                description = "Rainbow Grocery",
                accountId = "acct-1",
                accountName = "Checking",
                amount = -4250L,
                status = "cleared",
                memo = null,
                checkNumber = null,
                tags = listOf("food"),
                attachments = null,
                categoryId = null,
                splits = listOf(SplitModel("cat-1", 4250L, null, null, "Groceries")),
                isUnconfirmed = false,
                downloaded = true,
            ),
        )
    }

    override fun createTransactions(transactions: List<TransactionModel>) {
        createdTransactions.addAll(transactions)
    }

    override fun getNetWorth(
        asOfDateInt: Int?,
        balanceType: String,
        ignoreNetWorthFlags: Boolean,
        excludeChildrenOfExcludedParents: Boolean,
    ): NetWorthModel =
        NetWorthModel(
            date = asOfDateInt?.let(::formatDateInt) ?: "current",
            netWorth = 250000.75,
            netWorthFormatted = "250000.75",
            currency = "USD",
            balanceType = balanceType,
            ignoreNetWorthFlags = ignoreNetWorthFlags,
            excludeChildrenOfExcludedParents = excludeChildrenOfExcludedParents,
        )

    override fun getCurrencies(asOfDateInt: Int?): CurrenciesResponseModel =
        CurrenciesResponseModel(
            baseCurrency = "USD",
            asOfDate = formatDateInt(asOfDateInt ?: 20261122),
            currencies =
                listOf(
                    CurrencyModel("USD", "USD", "US Dollar", 2, 1.0, true),
                    CurrencyModel("EUR", "EUR", "Euro", 2, 1.08, false),
                ),
        )

    override fun getInvestments(
        asOfDateInt: Int?,
        accountId: String?,
        includeZeroBalance: Boolean,
    ): InvestmentsResponseModel =
        InvestmentsResponseModel(
            asOfDate = formatDateInt(asOfDateInt ?: 20261122),
            baseCurrency = "USD",
            totalValueBase = 15000.0,
            investments =
                listOf(
                    InvestmentModel(
                        accountId = "sec-acct-1",
                        parentAccountId = "inv-1",
                        accountName = "Vanguard Brokerage:VTI",
                        securityId = "VTI-ID",
                        ticker = "VTI",
                        securityName = "Vanguard Total Stock Market ETF",
                        shares = 50.0,
                        sharesFormatted = "50.0000",
                        currentPrice = 300.0,
                        totalValueBase = 15000.0,
                        currency = "USD",
                    ),
                ),
        )

    override fun getSecurityPrices(
        ticker: String?,
        securityId: String?,
        startDateInt: Int,
        endDateInt: Int,
    ): SecurityPricesResponseModel {
        if (ticker == "MISSING") throw IllegalArgumentException("Security not found")
        return SecurityPricesResponseModel(
            securityId = "VTI-ID",
            ticker = "VTI",
            name = "Vanguard Total Stock Market ETF",
            baseCurrency = "USD",
            prices =
                listOf(
                    SecurityPricePointModel("2026-11-20", 300.0, 302.0, 298.5, 100000L),
                    SecurityPricePointModel("2026-11-21", 301.25),
                ),
        )
    }

    override fun getSecurityPerformance(
        ticker: String?,
        securityId: String?,
        accountId: String?,
    ): SecurityPerformanceModel =
        SecurityPerformanceModel(
            securityId = "VTI-ID",
            ticker = "VTI",
            name = "Vanguard Total Stock Market ETF",
            baseCurrency = "USD",
            totalShares = 50.0,
            totalSharesFormatted = "50.0000",
            currentPrice = 300.0,
            currentValueBase = 15000.0,
            costBasisBase = 12000.0,
            unrealizedGainBase = 3000.0,
            roiPercent = 25.0,
            transactions =
                listOf(
                    SecurityTransactionModel(
                        date = "2025-01-15",
                        accountId = "sec-acct-1",
                        accountName = "Vanguard Brokerage:VTI",
                        description = "Buy VTI",
                        shares = 50.0,
                        sharesFormatted = "50.0000",
                        price = 240.0,
                    ),
                ),
        )

    override fun getAccountHierarchy(): AccountHierarchyNode =
        AccountHierarchyNode(
            id = "root",
            name = "Root",
            type = "root",
            children = listOf(AccountHierarchyNode("acct-1", "Checking", "bank")),
        )

    override fun getCategoryHierarchy(): List<AccountHierarchyNode> =
        listOf(AccountHierarchyNode("cat-1", "Groceries", "expense"))

    override fun getSecurityMaster(): List<SecurityMasterEntry> =
        listOf(SecurityMasterEntry("VTI-ID", "VTI", "Vanguard Total Stock Market ETF", 300.0))

    private fun formatDateInt(dateInt: Int): String {
        val s = dateInt.toString()
        return "${s.substring(0, 4)}-${s.substring(4, 6)}-${s.substring(6, 8)}"
    }
}
