package com.moneydance.modules.features.moneylens

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.infinitekind.moneydance.model.Account
import com.infinitekind.moneydance.model.AccountBook
import com.infinitekind.moneydance.model.CurrencyType
import com.infinitekind.moneydance.model.InvestFields
import com.infinitekind.moneydance.model.InvestTxnType
import com.infinitekind.moneydance.model.ParentTxn
import com.infinitekind.moneydance.model.Reminder
import com.infinitekind.moneydance.model.SplitTxn
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.LocalDate

fun main() {
    testEndToEndMcpServer()
    testStartStopRestartLifecycle()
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

private fun testStartStopRestartLifecycle() {
    val port = ServerSocket(0).use { it.localPort }
    val fakeRepo = FakeAccountRepository()
    val server = McpServer(fakeRepo, port = port)

    // Defaults to stopped
    check(!server.isRunning) { "Server should start stopped" }
    // Idempotent stop while stopped
    server.stop()
    check(!server.isRunning)

    try {
        server.start()
        check(server.isRunning) { "Server should be running after start()" }
        // Idempotent start while already running
        server.start()
        check(server.isRunning)

        // Stop and verify idempotency
        server.stop()
        check(!server.isRunning) { "Server should be stopped after stop()" }
        server.stop()
        check(!server.isRunning)

        // Restart cleanly on the same port and serve an initialize request
        server.start()
        check(server.isRunning) { "Server should restart cleanly" }

        val client = HttpClient.newHttpClient()
        val req =
            HttpRequest
                .newBuilder(URI.create(server.endpointUrl))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(
                    HttpRequest.BodyPublishers.ofString(
                        """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"lifecycle-test","version":"1.0"}}}""",
                    ),
                ).build()
        val res = client.send(req, HttpResponse.BodyHandlers.ofString())
        check(res.statusCode() == 200) { "Restarted server failed HTTP check: ${res.statusCode()} ${res.body()}" }
    } finally {
        server.stop()
        check(!server.isRunning)
    }
}

private fun testNullBookHandling() {
    val repo =
        MoneydanceAccountRepository(
            accountBookSupplier = { null },
            moneydanceVersionSupplier = { "2024.4" },
            moneydanceBuildSupplier = { "5253" },
        )
    val ping = repo.ping(McpServer.SERVER_VERSION)
    check(ping.status == "pong")
    check(ping.dataFile == "none")
    check(ping.baseCurrency == null)
    check(repo.listAccounts().isEmpty())
    check(repo.listCategories().isEmpty())
    check(repo.listTags().tags.isEmpty())
    check(repo.getTransactions(accountId = null, afterDate = LocalDate.of(2026, 1, 1)).isEmpty())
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

        // 2. Verify all 17 tools are listed
        val toolsRes = sendRpc("tools/list")!!
        val toolNames = toolsRes["result"]["tools"].map { it["name"].asText() }.toSet()
        val expectedTools =
            setOf(
                "hello",
                "ping",
                "list_accounts",
                "list_categories",
                "list_tags",
                "get_transactions",
                "create_transactions",
                "get_spending_trends",
                "get_reminders",
                "get_net_worth",
                "get_net_worth_history",
                "get_currencies",
                "get_investments",
                "get_investment_income",
                "get_security_prices",
                "update_security_prices",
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

        val tagsRes = callTool("list_tags", mapOf("min_date" to "2026-01-01"))
        check(tagsRes["structuredContent"]["total_tags"].asInt() == 2)
        check(tagsRes["structuredContent"]["tags"][0]["tag"].asText() == "food")

        // Cross-account get_transactions (no account_id) with tag filters
        val crossTxns =
            callTool(
                "get_transactions",
                mapOf(
                    "min_date" to "2026-11-01",
                    "max_date" to "2026-11-22",
                    "category_id" to "cat-1",
                    "include_tags" to listOf("food"),
                    "exclude_tags" to listOf("one-time"),
                    "limit" to 10,
                ),
            )
        check(crossTxns["structuredContent"]["transactions"].size() == 1)
        check(fakeRepo.lastTxnAccountId == null)
        check(fakeRepo.lastTxnCategoryId == "cat-1")
        check(fakeRepo.lastTxnIncludeTags == setOf("food"))
        check(fakeRepo.lastTxnExcludeTags == setOf("one-time"))
        check(fakeRepo.lastTxnLimit == 10)

        val trendsRes =
            callTool(
                "get_spending_trends",
                mapOf(
                    "start_date" to "2025-01-01",
                    "end_date" to "2026-12-31",
                    "granularity" to "year",
                    "exclude_tags" to listOf("one-time"),
                    "rollup_depth" to 1,
                ),
            )
        check(trendsRes["structuredContent"]["summary"]["total_expense"].asDouble() == 48000.0)
        check(trendsRes["structuredContent"]["categories"].size() == 2)

        val remindersRes =
            callTool(
                "get_reminders",
                mapOf("start_date" to "2026-11-22", "end_date" to "2027-11-21"),
            )
        check(remindersRes["structuredContent"]["summary"]["transaction_reminders"].asInt() == 1)
        check(remindersRes["structuredContent"]["reminders"][0]["occurrences_in_window"].asInt() == 12)

        val nwHistRes =
            callTool(
                "get_net_worth_history",
                mapOf(
                    "start_date" to "2026-01-01",
                    "end_date" to "2026-11-22",
                    "interval" to "quarter",
                    "include_accounts" to true,
                ),
            )
        check(nwHistRes["structuredContent"]["points"].size() == 2)
        check(nwHistRes["structuredContent"]["summary"]["end_net_worth"].asDouble() == 250000.75)

        val invIncRes =
            callTool(
                "get_investment_income",
                mapOf(
                    "start_date" to "2026-01-01",
                    "end_date" to "2026-11-22",
                    "granularity" to "year",
                    "include_transactions" to true,
                ),
            )
        check(invIncRes["structuredContent"]["summary"]["total_dividends"].asDouble() == 1800.0)
        check(invIncRes["structuredContent"]["summary"]["realized_long_term_gain"].asDouble() == 2500.0)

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

        val updatePrices =
            callTool(
                "update_security_prices",
                mapOf(
                    "ticker" to "VTI",
                    "prices" to
                        listOf(
                            mapOf("date" to "2026-11-24", "price" to 305.50, "volume" to 120000),
                        ),
                ),
            )
        check(updatePrices["structuredContent"]["updated_count"].asInt() == 1)
        check(updatePrices["structuredContent"]["current_price"].asDouble() == 305.50)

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

    val ping = repo.ping(McpServer.SERVER_VERSION)
    check(ping.status == "pong")
    check(ping.moneydanceBuild == "5253")
    check(ping.baseCurrency == usd.idString)

    val accounts = repo.listAccounts()
    val checkingModel =
        accounts.firstOrNull { it.name == "Checking" }
            ?: error("Checking not found in accounts: $accounts")
    check(checkingModel.balance == 957.50) { "Expected checking balance 957.50, got ${checkingModel.balance}" }
    check(checkingModel.balanceBase == 957.50)

    val allTxns =
        repo.getTransactions(
            accountId = null,
            afterDate = LocalDate.of(2026, 11, 1),
            beforeDate = LocalDate.of(2026, 11, 30),
        )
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
            afterDate = LocalDate.of(2026, 11, 1),
            beforeDate = LocalDate.of(2026, 11, 30),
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

    val updatedPrices =
        repo.updateSecurityPrices(
            tickerOrId = "VTI",
            prices = listOf(SecurityPriceModel(date = LocalDate.of(2026, 11, 24), price = 305.0, volume = 50000L)),
        )
    check(updatedPrices.updatedCount == 1)
    check(updatedPrices.currentPrice != null && Math.abs(updatedPrices.currentPrice!! - 305.0) < 0.01)

    // --- Retirement & Spending Analytics Runtime Tests ---
    // Hierarchical categories: Food -> Food:Groceries (reuse existing), Food:Dining; plus Salary (income) and Dividends (income)
    val foodParent = Account(book)
    foodParent.accountType = Account.AccountType.EXPENSE
    foodParent.accountName = "Food"
    foodParent.currencyType = usd
    foodParent.parentAccount = root
    rootSubs.add(foodParent)
    acctMap[foodParent.uuid] = foodParent

    @Suppress("UNCHECKED_CAST")
    val foodSubs = subAccountsField.get(foodParent) as MutableList<Account>

    val dining = Account(book)
    dining.accountType = Account.AccountType.EXPENSE
    dining.accountName = "Dining"
    dining.currencyType = usd
    dining.parentAccount = foodParent
    foodSubs.add(dining)
    acctMap[dining.uuid] = dining

    val foodGroceries = Account(book)
    foodGroceries.accountType = Account.AccountType.EXPENSE
    foodGroceries.accountName = "Market"
    foodGroceries.currencyType = usd
    foodGroceries.parentAccount = foodParent
    foodSubs.add(foodGroceries)
    acctMap[foodGroceries.uuid] = foodGroceries

    val salary = Account(book)
    salary.accountType = Account.AccountType.INCOME
    salary.accountName = "Salary"
    salary.currencyType = usd
    salary.parentAccount = root
    rootSubs.add(salary)
    acctMap[salary.uuid] = salary

    val divIncomeCat = Account(book)
    divIncomeCat.accountType = Account.AccountType.INCOME
    divIncomeCat.accountName = "Dividends"
    divIncomeCat.currencyType = usd
    divIncomeCat.parentAccount = root
    rootSubs.add(divIncomeCat)
    acctMap[divIncomeCat.uuid] = divIncomeCat

    val creditCard = Account(book)
    creditCard.accountType = Account.AccountType.CREDIT_CARD
    creditCard.accountName = "Visa"
    creditCard.currencyType = usd
    creditCard.parentAccount = root
    rootSubs.add(creditCard)
    acctMap[creditCard.uuid] = creditCard

    fun addExpenseOrIncome(
        dateInt: Int,
        acct: Account,
        cat: Account,
        desc: String,
        splitValueMinor: Long,
        parentTags: List<String> = emptyList(),
        splitTags: List<String> = emptyList(),
    ) {
        val p =
            ParentTxn.makeParentTxn(
                book,
                dateInt,
                dateInt,
                -1L,
                "",
                acct,
                desc,
                "",
                -1L,
                ParentTxn.STATUS_CLEARED,
            )
        if (parentTags.isNotEmpty()) p.keywords = parentTags
        val s =
            SplitTxn.makeSplitTxn(
                p,
                splitValueMinor,
                splitValueMinor,
                1.0,
                cat,
                "",
                -1L,
                ParentTxn.STATUS_CLEARED,
            )
        if (splitTags.isNotEmpty()) s.keywords = splitTags
        p.addSplit(s)
        book.transactionSet.addNewTxn(p)
    }

    // 2025 baseline spending & income
    addExpenseOrIncome(20250615, checking, foodGroceries, "2025 Market", 10000L, parentTags = listOf("essential"))
    addExpenseOrIncome(20250620, creditCard, dining, "2025 Bistro", 5000L)
    addExpenseOrIncome(20250630, checking, salary, "2025 Paycheck", -100000L) // income split is negative

    // 2026 spending (+20% on Market, plus one-off tagged expense, plus a refund, plus a CC payment transfer)
    addExpenseOrIncome(20260615, checking, foodGroceries, "2026 Market", 15000L, parentTags = listOf("Essential"))
    addExpenseOrIncome(20260616, checking, foodGroceries, "2026 Market Refund", -3000L) // net 2026 Market = $120.00
    addExpenseOrIncome(20260620, creditCard, dining, "2026 Vacation Dinner", 20000L, splitTags = listOf("one-time", "trip"))
    addExpenseOrIncome(20260630, checking, salary, "2026 Paycheck", -110000L)
    // Transfer from Checking to Visa (should NOT show up in spending trends)
    addExpenseOrIncome(20260625, checking, creditCard, "Visa Payment", 25000L)

    // Test listTags
    val tags = repo.listTags(minDateInt = 20250101, maxDateInt = 20261231)
    check(tags.totalTags == 3) { "Expected 3 unique tags, got $tags" }
    val essentialTag = tags.tags.first { it.tag.equals("essential", ignoreCase = true) }
    check(essentialTag.transactionCount == 2) { "Expected essential count 2, got $essentialTag" }
    check(essentialTag.firstDate == "2025-06-15" && essentialTag.lastDate == "2026-06-15")

    // Test getTransactions tag filtering
    val onlyOneTime =
        repo.getTransactions(
            accountId = null,
            afterDate = LocalDate.of(2025, 1, 1),
            beforeDate = LocalDate.of(2026, 12, 31),
            includeTags = setOf("ONE-TIME"),
        )
    check(onlyOneTime.size == 1 && onlyOneTime[0].description == "2026 Vacation Dinner") {
        "Expected 1 one-time txn, got $onlyOneTime"
    }
    val withoutOneTime =
        repo.getTransactions(
            accountId = null,
            afterDate = LocalDate.of(2026, 6, 1),
            beforeDate = LocalDate.of(2026, 6, 30),
            excludeTags = setOf("one-time"),
        )
    check(withoutOneTime.none { it.description == "2026 Vacation Dinner" })

    // Test getSpendingTrends (multi-year, exclude one-time, rollup_depth=1)
    val trends =
        repo.getSpendingTrends(
            startDateInt = 20250101,
            endDateInt = 20261231,
            granularity = "year",
            excludeTags = setOf("one-time"),
            rollupDepth = 1,
        )
    check(trends.monthsCovered == 24.0) { "Expected 24.0 months covered, got ${trends.monthsCovered}" }
    // Expenses without one-time: 2025 = $100 + $50 = $150; 2026 = ($150 - $30 refund) + $42.50 (Nov Organic Market) = $162.50 -> Total = $312.50
    check(Math.abs(trends.summary.totalExpense - 312.50) < 0.01) {
        "Expected totalExpense 312.50, got ${trends.summary.totalExpense}"
    }
    // Income: 2025 = $1000; 2026 = $1100 -> Total = $2100.00
    check(Math.abs(trends.summary.totalIncome - 2100.00) < 0.01) {
        "Expected totalIncome 2100.00, got ${trends.summary.totalIncome}"
    }
    check(trends.yearlySummary != null && trends.yearlySummary!!.size == 2)
    val foodRollup =
        trends.categories.firstOrNull { it.topLevelCategory == "Food" && it.type == "expense" }
            ?: error("Food rollup not found in ${trends.categories}")
    check(Math.abs(foodRollup.total - 270.00) < 0.01) { "Expected Food rollup 270.00, got $foodRollup" }
    // 2025 Food = $150, 2026 Food (excl one-time) = $120 => YoY = -20.0%
    check(foodRollup.yoyChangePercent == -20.0) { "Expected Food YoY -20.0%, got ${foodRollup.yoyChangePercent}" }

    // Test getReminders
    val reminderTxn =
        ParentTxn.makeParentTxn(
            book,
            20261201,
            20261201,
            -1L,
            "",
            checking,
            "Property Tax",
            "Annual tax",
            -1L,
            ParentTxn.STATUS_UNRECONCILED,
        )
    reminderTxn.addSplit(
        SplitTxn.makeSplitTxn(
            reminderTxn,
            600000L,
            600000L,
            1.0,
            groceries,
            "Annual tax",
            -1L,
            ParentTxn.STATUS_UNRECONCILED,
        ),
    )
    val reminder = Reminder(book)
    reminder.reminderType = Reminder.Type.TRANSACTION
    reminder.description = "Property Tax"
    reminder.initialDateInt = 20261201
    reminder.repeatYearly = true
    reminder.transaction = reminderTxn
    book.reminders.addReminder(reminder)

    val reminders = repo.getReminders(startDateInt = 20261122, endDateInt = 20271121)
    check(reminders.summary.transactionReminders == 1) { "Expected 1 reminder, got $reminders" }
    check(reminders.reminders[0].occurrencesInWindow == 1) { "Expected 1 occurrence, got ${reminders.reminders[0]}" }
    check(reminders.reminders[0].upcomingDates == listOf("2026-12-01"))
    check(Math.abs(reminders.summary.projectedExpenseTotal - 6000.0) < 0.01)

    // Test getNetWorthHistory
    val nwHist =
        repo.getNetWorthHistory(
            startDateInt = 20250601,
            endDateInt = 20260630,
            interval = "year",
            includeAccounts = true,
        )
    check(nwHist.points.size == 2) { "Expected 2 yearly points, got ${nwHist.points}" }
    check(nwHist.accounts != null && nwHist.accounts!!.isNotEmpty())
    for (pt in nwHist.points) {
        check(Math.abs((pt.assetsTotal + pt.liabilitiesTotal) - pt.netWorth) < 0.02) {
            "Expected assets + liabilities == netWorth on $pt"
        }
    }

    // Test getInvestmentIncome (dividend + reinvested dividend + buy & long-term sell realized gain)
    val brokerage = Account(book)
    brokerage.accountType = Account.AccountType.INVESTMENT
    brokerage.accountName = "Vanguard Taxable"
    brokerage.currencyType = usd
    brokerage.parentAccount = root
    rootSubs.add(brokerage)
    acctMap[brokerage.uuid] = brokerage

    @Suppress("UNCHECKED_CAST")
    val brokSubs = subAccountsField.get(brokerage) as MutableList<Account>
    val vtiAcct = Account(book)
    vtiAcct.accountType = Account.AccountType.SECURITY
    vtiAcct.accountName = "VTI"
    vtiAcct.currencyType = vti
    vtiAcct.parentAccount = brokerage
    brokSubs.add(vtiAcct)
    acctMap[vtiAcct.uuid] = vtiAcct

    // Buy 10 shares of VTI @ $200 on 2024-01-10 ($2,000 cost basis)
    val buyTxn = ParentTxn.makeParentTxn(book, 20240110, 20240110, -1L, "", brokerage, "Buy VTI", "", -1L, ParentTxn.STATUS_CLEARED)
    InvestFields().apply {
        setFieldStatus(InvestTxnType.BUY, buyTxn)
        date = 20240110
        taxDate = 20240110
        security = vtiAcct
        shares = 100000L // 10.0000 shares (4 decimal places)
        price = 1.0 / 200.0
        amount = 200000L // $2,000.00
        fee = 0L
        storeFields(buyTxn)
    }
    book.transactionSet.addNewTxn(buyTxn)

    // Cash Dividend $150 on 2026-03-15
    val divTxn = ParentTxn.makeParentTxn(book, 20260315, 20260315, -1L, "", brokerage, "VTI Div", "", -1L, ParentTxn.STATUS_CLEARED)
    InvestFields().apply {
        setFieldStatus(InvestTxnType.DIVIDEND, divTxn)
        date = 20260315
        taxDate = 20260315
        security = vtiAcct
        category = divIncomeCat
        amount = 15000L // $150.00
        storeFields(divTxn)
    }
    book.transactionSet.addNewTxn(divTxn)

    // Reinvested Dividend $100 on 2026-06-15
    val divReinvTxn = ParentTxn.makeParentTxn(book, 20260615, 20260615, -1L, "", brokerage, "VTI Div Reinv", "", -1L, ParentTxn.STATUS_CLEARED)
    InvestFields().apply {
        setFieldStatus(InvestTxnType.DIVIDEND_REINVEST, divReinvTxn)
        date = 20260615
        taxDate = 20260615
        security = vtiAcct
        category = divIncomeCat
        shares = 3333L // 0.3333 shares
        price = 1.0 / 300.0
        amount = 10000L // $100.00
        storeFields(divReinvTxn)
    }
    book.transactionSet.addNewTxn(divReinvTxn)

    // Long-term Sale of 5 shares @ $300 on 2026-09-15 ($1,500 proceeds - $1,000 basis = $500 LT gain)
    val sellTxn = ParentTxn.makeParentTxn(book, 20260915, 20260915, -1L, "", brokerage, "Sell VTI", "", -1L, ParentTxn.STATUS_CLEARED)
    InvestFields().apply {
        setFieldStatus(InvestTxnType.SELL, sellTxn)
        date = 20260915
        taxDate = 20260915
        security = vtiAcct
        shares = 50000L // 5.0000 shares
        price = 1.0 / 300.0
        amount = 150000L // $1,500.00
        fee = 0L
        storeFields(sellTxn)
    }
    book.transactionSet.addNewTxn(sellTxn)

    val invIncome =
        repo.getInvestmentIncome(
            startDateInt = 20260101,
            endDateInt = 20261231,
            granularity = "year",
            includeRealizedGains = true,
            includeTransactions = true,
        )
    check(Math.abs(invIncome.summary.dividendsCash - 150.0) < 0.01) {
        "Expected dividendsCash 150.0, got ${invIncome.summary}"
    }
    check(Math.abs(invIncome.summary.dividendsReinvested - 100.0) < 0.01) {
        "Expected dividendsReinvested 100.0, got ${invIncome.summary}"
    }
    check(Math.abs(invIncome.summary.totalDividends - 250.0) < 0.01)
    check(Math.abs(invIncome.summary.totalProceeds - 1500.0) < 0.01) {
        "Expected totalProceeds 1500.0, got ${invIncome.summary}"
    }
    // Average cost basis includes the 10-share buy ($2,000) + 0.3333-share reinvested dividend ($100) = $2,100 / 10.3333 * 5 = $1,016.13
    check(Math.abs(invIncome.summary.totalCostBasis - 1016.13) < 0.05) {
        "Expected totalCostBasis ~1016.13, got ${invIncome.summary}"
    }
    check(Math.abs(invIncome.summary.realizedLongTermGain - 483.87) < 0.05) {
        "Expected realizedLongTermGain ~483.87, got ${invIncome.summary}"
    }
    check(invIncome.bySecurity.any { it.ticker == "VTI" })
    check(invIncome.events != null && invIncome.events!!.size == 3)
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
    var lastTxnIncludeTags: Set<String>? = null
    var lastTxnExcludeTags: Set<String>? = null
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
                type = AccountKind.BANK,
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
                type = AccountKind.EXPENSE,
                currencyCode = "USD",
                decimalPlaces = 2,
                parentId = null,
                inactive = false,
            ),
        )

    override fun getTransactions(
        accountId: String?,
        afterDate: LocalDate,
        beforeDate: LocalDate?,
        description: String?,
        isUnconfirmed: Boolean?,
        categoryId: String?,
        includeSubaccounts: Boolean,
        includeTags: Set<String>?,
        excludeTags: Set<String>?,
        limit: Int?,
    ): List<TransactionModel> {
        lastTxnAccountId = accountId
        lastTxnCategoryId = categoryId
        lastTxnIncludeTags = includeTags
        lastTxnExcludeTags = excludeTags
        lastTxnLimit = limit
        return listOf(
            TransactionModel(
                id = "txn-1",
                date = LocalDate.of(2026, 11, 21),
                taxDate = null,
                description = "Rainbow Grocery",
                accountId = "acct-1",
                accountName = "Checking",
                amount = -4250L,
                status = TransactionStatus.CLEARED,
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

    override fun updateSecurityPrices(
        tickerOrId: String,
        prices: List<SecurityPriceModel>,
    ): UpdateSecurityPricesResult =
        UpdateSecurityPricesResult(
            ticker = tickerOrId,
            securityId = "VTI-ID",
            securityName = "Vanguard Total Stock Market ETF",
            updatedCount = prices.size,
            firstDate = prices.minOfOrNull { it.date },
            lastDate = prices.maxOfOrNull { it.date },
            currentPrice = prices.maxByOrNull { it.date }?.effectivePrice,
        )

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

    override fun listTags(
        minDateInt: Int?,
        maxDateInt: Int?,
    ): TagsResponseModel =
        TagsResponseModel(
            totalTags = 2,
            tags =
                listOf(
                    TagSummaryModel("food", 14, "2026-01-05", "2026-11-21"),
                    TagSummaryModel("one-time", 2, "2026-04-10", "2026-08-18"),
                ),
        )

    override fun getSpendingTrends(
        startDateInt: Int,
        endDateInt: Int,
        granularity: String,
        type: String,
        categoryIds: Set<String>?,
        accountIds: Set<String>?,
        includeTags: Set<String>?,
        excludeTags: Set<String>?,
        rollupDepth: Int?,
        includeUnconfirmed: Boolean,
        useTaxDate: Boolean,
        topNCategories: Int?,
    ): SpendingTrendsResponseModel =
        SpendingTrendsResponseModel(
            startDate = formatDateInt(startDateInt),
            endDate = formatDateInt(endDateInt),
            granularity = granularity,
            baseCurrency = "USD",
            periodCount = 2,
            monthsCovered = 24.0,
            summary =
                SpendingTrendsSummaryModel(
                    totalIncome = 120000.0,
                    totalExpense = 48000.0,
                    netCashFlow = 72000.0,
                    savingsRatePercent = 60.0,
                    avgMonthlyIncome = 5000.0,
                    avgMonthlyExpense = 2000.0,
                    avgMonthlyNet = 3000.0,
                    transactionCount = 240,
                ),
            periods =
                listOf(
                    SpendingPeriodModel("2025", 58000.0, 23000.0, 35000.0, 118),
                    SpendingPeriodModel("2026", 62000.0, 25000.0, 37000.0, 122),
                ),
            yearlySummary =
                listOf(
                    SpendingYearSummaryModel(2025, 58000.0, 23000.0, 35000.0, null, null, 118),
                    SpendingYearSummaryModel(2026, 62000.0, 25000.0, 37000.0, 8.7, 6.9, 122),
                ),
            categories =
                listOf(
                    SpendingCategoryTrendModel(
                        categoryId = "cat-1",
                        categoryName = "Food",
                        topLevelCategory = "Food",
                        type = "expense",
                        total = 48000.0,
                        monthlyAverage = 2000.0,
                        periodAverage = 24000.0,
                        shareOfTypePercent = 100.0,
                        transactionCount = 216,
                        minPeriod = 23000.0,
                        maxPeriod = 25000.0,
                        yoyChangePercent = 8.7,
                        byPeriod = mapOf("2025" to 23000.0, "2026" to 25000.0),
                    ),
                    SpendingCategoryTrendModel(
                        categoryId = "cat-inc-1",
                        categoryName = "Salary",
                        topLevelCategory = "Salary",
                        type = "income",
                        total = 120000.0,
                        monthlyAverage = 5000.0,
                        periodAverage = 60000.0,
                        shareOfTypePercent = 100.0,
                        transactionCount = 24,
                        minPeriod = 58000.0,
                        maxPeriod = 62000.0,
                        yoyChangePercent = 6.9,
                        byPeriod = mapOf("2025" to 58000.0, "2026" to 62000.0),
                    ),
                ),
        )

    override fun getReminders(
        startDateInt: Int,
        endDateInt: Int,
        includeNotes: Boolean,
        includeExpired: Boolean,
        accountId: String?,
    ): RemindersResponseModel =
        RemindersResponseModel(
            startDate = formatDateInt(startDateInt),
            endDate = formatDateInt(endDateInt),
            baseCurrency = "USD",
            summary =
                RemindersSummaryModel(
                    totalReminders = 1,
                    transactionReminders = 1,
                    noteReminders = 0,
                    projectedIncomeTotal = 0.0,
                    projectedExpenseTotal = 1800.0,
                    projectedTransferTotal = 0.0,
                    projectedNetCashFlow = -1800.0,
                ),
            byCategory =
                listOf(
                    ReminderCategoryForecastModel("cat-util", "Utilities", "expense", 1800.0, 12),
                ),
            reminders =
                listOf(
                    ReminderModel(
                        id = "rem-1",
                        description = "Electric Bill",
                        reminderType = "transaction",
                        schedule = "monthly (day 1)",
                        initialDate = "2025-01-01",
                        nextDueDate = "2026-12-01",
                        autoCommitDays = 0,
                        isLoanReminder = false,
                        accountId = "acct-1",
                        accountName = "Checking",
                        currencyCode = "USD",
                        amountNative = -150.0,
                        amountBase = -150.0,
                        flowType = "expense",
                        splits = listOf(ReminderSplitModel("cat-util", "Utilities", "expense", 150.0)),
                        occurrencesInWindow = 12,
                        upcomingDates =
                            listOf(
                                "2026-12-01",
                                "2027-01-01",
                                "2027-02-01",
                                "2027-03-01",
                                "2027-04-01",
                                "2027-05-01",
                                "2027-06-01",
                                "2027-07-01",
                                "2027-08-01",
                                "2027-09-01",
                                "2027-10-01",
                                "2027-11-01",
                            ),
                        projectedTotalBase = -1800.0,
                    ),
                ),
        )

    override fun getNetWorthHistory(
        startDateInt: Int,
        endDateInt: Int,
        interval: String,
        accountIds: Set<String>?,
        includeAccounts: Boolean,
        clearedOnly: Boolean,
        ignoreNetWorthFlags: Boolean,
        excludeChildrenOfExcludedParents: Boolean,
    ): NetWorthHistoryResponseModel =
        NetWorthHistoryResponseModel(
            startDate = formatDateInt(startDateInt),
            endDate = formatDateInt(endDateInt),
            interval = interval,
            baseCurrency = "USD",
            summary =
                NetWorthHistorySummaryModel(
                    pointCount = 2,
                    startNetWorth = 220000.0,
                    endNetWorth = 250000.75,
                    absoluteChange = 30000.75,
                    percentChange = 13.64,
                    minNetWorth = 220000.0,
                    minDate = "2026-03-31",
                    maxNetWorth = 250000.75,
                    maxDate = "2026-11-22",
                ),
            points =
                listOf(
                    NetWorthHistoryPointModel(
                        date = "2026-03-31",
                        netWorth = 220000.0,
                        assetsTotal = 225000.0,
                        liabilitiesTotal = -5000.0,
                        byType = mapOf("bank" to 25000.0, "credit_card" to -5000.0, "investment" to 200000.0),
                    ),
                    NetWorthHistoryPointModel(
                        date = "2026-11-22",
                        netWorth = 250000.75,
                        assetsTotal = 252000.75,
                        liabilitiesTotal = -2000.0,
                        byType = mapOf("bank" to 22000.75, "credit_card" to -2000.0, "investment" to 230000.0),
                    ),
                ),
            accounts =
                if (includeAccounts) {
                    listOf(
                        AccountBalanceSeriesModel(
                            accountId = "acct-1",
                            accountName = "Checking",
                            type = "bank",
                            balances = mapOf("2026-03-31" to 25000.0, "2026-11-22" to 22000.75),
                        ),
                    )
                } else {
                    null
                },
        )

    override fun getInvestmentIncome(
        startDateInt: Int,
        endDateInt: Int,
        granularity: String,
        accountIds: Set<String>?,
        includeRealizedGains: Boolean,
        includeTransactions: Boolean,
    ): InvestmentIncomeResponseModel =
        InvestmentIncomeResponseModel(
            startDate = formatDateInt(startDateInt),
            endDate = formatDateInt(endDateInt),
            granularity = granularity,
            baseCurrency = "USD",
            summary =
                InvestmentIncomeSummaryModel(
                    dividendsCash = 1200.0,
                    dividendsReinvested = 600.0,
                    totalDividends = 1800.0,
                    miscIncome = 200.0,
                    investmentExpenses = 50.0,
                    netInvestmentIncome = 1950.0,
                    realizedShortTermGain = 0.0,
                    realizedLongTermGain = 2500.0,
                    realizedTotalGain = 2500.0,
                    totalProceeds = 10000.0,
                    totalCostBasis = 7500.0,
                    totalTaxableInvestmentReturn = 4450.0,
                    incomeEventCount = 4,
                    saleEventCount = 1,
                ),
            periods =
                listOf(
                    InvestmentIncomePeriodModel(
                        period = "2026",
                        dividendsCash = 1200.0,
                        dividendsReinvested = 600.0,
                        miscIncome = 200.0,
                        investmentExpenses = 50.0,
                        netInvestmentIncome = 1950.0,
                        realizedShortTermGain = 0.0,
                        realizedLongTermGain = 2500.0,
                        realizedTotalGain = 2500.0,
                    ),
                ),
            byAccount =
                listOf(
                    InvestmentIncomeAccountModel(
                        accountId = "inv-1",
                        accountName = "Vanguard Brokerage",
                        dividendsCash = 1200.0,
                        dividendsReinvested = 600.0,
                        miscIncome = 200.0,
                        investmentExpenses = 50.0,
                        netInvestmentIncome = 1950.0,
                        realizedShortTermGain = 0.0,
                        realizedLongTermGain = 2500.0,
                        realizedTotalGain = 2500.0,
                    ),
                ),
            bySecurity =
                listOf(
                    InvestmentIncomeSecurityModel(
                        securityId = "VTI-ID",
                        ticker = "VTI",
                        securityName = "Vanguard Total Stock Market ETF",
                        dividendsCash = 1200.0,
                        dividendsReinvested = 600.0,
                        miscIncome = 200.0,
                        realizedShortTermGain = 0.0,
                        realizedLongTermGain = 2500.0,
                        realizedTotalGain = 2500.0,
                    ),
                ),
            events =
                if (includeTransactions) {
                    listOf(
                        InvestmentIncomeEventModel(
                            date = "2026-09-15",
                            accountId = "inv-1",
                            accountName = "Vanguard Brokerage",
                            eventType = "realized_gain",
                            securityId = "VTI-ID",
                            ticker = "VTI",
                            securityName = "Vanguard Total Stock Market ETF",
                            description = "Sell VTI",
                            proceedsBase = 10000.0,
                            costBasisBase = 7500.0,
                            shortTermGainBase = 0.0,
                            longTermGainBase = 2500.0,
                            realizedGainBase = 2500.0,
                        ),
                    )
                } else {
                    null
                },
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
