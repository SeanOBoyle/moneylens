package com.moneydance.modules.features.moneylens

import com.infinitekind.moneydance.model.AbstractTxn
import com.infinitekind.moneydance.model.Account
import com.infinitekind.moneydance.model.Account.AccountType
import com.infinitekind.moneydance.model.AccountBook
import com.infinitekind.moneydance.model.AccountUtil
import com.infinitekind.moneydance.model.CurrencySnapshot
import com.infinitekind.moneydance.model.CurrencyType
import com.infinitekind.moneydance.model.CurrencyUtil
import com.infinitekind.moneydance.model.DateRange
import com.infinitekind.moneydance.model.InvestFields
import com.infinitekind.moneydance.model.InvestTxnType
import com.infinitekind.moneydance.model.InvestUtil
import com.infinitekind.moneydance.model.ParentTxn
import com.infinitekind.moneydance.model.SplitTxn
import com.infinitekind.moneydance.model.TotalAmount
import com.infinitekind.moneydance.model.TxnUtil
import com.moneydance.apps.md.controller.Util
import java.time.LocalDate
import java.util.Locale

class MoneydanceAccountRepository(
    private val accountBookSupplier: () -> AccountBook?,
    private val moneydanceVersionSupplier: () -> String? = { null },
    private val moneydanceBuildSupplier: () -> String = { "unknown" },
) : AccountRepository {
    private val accountTypes =
        setOf(
            AccountType.BANK,
            AccountType.CREDIT_CARD,
            AccountType.INVESTMENT,
            AccountType.SECURITY,
            AccountType.ASSET,
            AccountType.LIABILITY,
            AccountType.LOAN,
        )

    private val categoryTypes =
        setOf(
            AccountType.EXPENSE,
            AccountType.INCOME,
        )

    override fun ping(serverVersion: String): PingModel {
        val book = accountBookSupplier()
        return PingModel(
            status = "pong",
            moneydanceVersion = runCatching { moneydanceVersionSupplier() }.getOrNull(),
            moneydanceBuild = runCatching { moneydanceBuildSupplier() }.getOrDefault("unknown"),
            dataFile = book?.name ?: "none",
            baseCurrency = book?.currencies?.baseType?.idString,
            serverVersion = serverVersion,
        )
    }

    override fun listAccounts(filter: AccountFilter): List<AccountModel> =
        listByFilter(filter, accountTypes, populateBalanceAndMetadata = filter.includeBalances)

    override fun listCategories(filter: AccountFilter): List<AccountModel> =
        listByFilter(filter, categoryTypes, populateBalanceAndMetadata = false)

    private fun listByFilter(
        filter: AccountFilter,
        allowed: Set<AccountType>,
        populateBalanceAndMetadata: Boolean,
    ): List<AccountModel> {
        val book = accountBookSupplier() ?: return emptyList()
        val typeFilter = filter.types?.map { it.toAccountType() }?.toSet()
        val base = book.currencies.baseType
        val today = todayDateInt()
        val effectiveDate = filter.asOfDateInt ?: today
        val useLiveBalance = filter.asOfDateInt == null && !filter.clearedOnly

        return book.rootAccount
            .descendantsAndSelf()
            .filter { it.accountType in allowed }
            .filter { account ->
                if (!filter.includeInactive && account.accountIsInactive) return@filter false
                if (!filter.includeHidden && account.hideOnHomePage) return@filter false
                if (typeFilter != null && account.accountType !in typeFilter) return@filter false
                if (filter.id != null && account.uuid != filter.id) return@filter false
                if (filter.name != null && !account.accountName.contains(filter.name, ignoreCase = true)) {
                    return@filter false
                }
                true
            }.map { account ->
                toAccountModel(
                    book = book,
                    account = account,
                    base = base,
                    effectiveDate = effectiveDate,
                    useLiveBalance = useLiveBalance,
                    clearedOnly = filter.clearedOnly,
                    populateBalanceAndMetadata = populateBalanceAndMetadata,
                )
            }.let { seq ->
                if (filter.limit != null) seq.take(filter.limit) else seq
            }.toList()
    }

    private fun toAccountModel(
        book: AccountBook,
        account: Account,
        base: CurrencyType,
        effectiveDate: Int,
        useLiveBalance: Boolean,
        clearedOnly: Boolean,
        populateBalanceAndMetadata: Boolean,
    ): AccountModel {
        val parentId =
            if (account.parentAccount != null && account.parentAccount.accountType != AccountType.ROOT) {
                account.parentAccount.uuid
            } else {
                null
            }

        if (!populateBalanceAndMetadata) {
            return AccountModel(
                id = account.uuid,
                name = account.accountName,
                fullName = account.fullAccountName,
                type = account.accountType.toAccountKind(),
                currencyCode = account.currencyType.idString,
                decimalPlaces = account.currencyType.decimalPlaces,
                parentId = parentId,
                inactive = account.accountIsInactive,
            )
        }

        val curr = account.currencyType
        val rawBalance: Long
        var dataQuality: String? = null
        if (useLiveBalance) {
            rawBalance = account.balance
        } else {
            val historical = AccountUtil.getBalanceAsOfDate(book, account, effectiveDate, clearedOnly)
            if (historical == Long.MIN_VALUE) {
                rawBalance = 0L
                dataQuality = "warning: balance unavailable for this date"
            } else {
                rawBalance = historical
            }
        }

        val balanceBaseRaw = CurrencyUtil.convertValue(rawBalance, curr, base, effectiveDate)
        val recursiveBalanceBaseRaw =
            calculateRecursiveBalanceBase(book, account, effectiveDate, useLiveBalance, clearedOnly, base)
        val recursiveBalanceRaw = CurrencyUtil.convertValue(recursiveBalanceBaseRaw, base, curr, effectiveDate)

        val ticker = curr.tickerSymbol?.trim()?.ifEmpty { null }
        val notes = account.accountDescription?.trim()?.ifEmpty { null }
        var interestRate: Double? = null
        val accountNumber =
            when (account.accountType) {
                AccountType.BANK -> account.bankAccountNumber
                AccountType.INVESTMENT -> account.investAccountNumber
                AccountType.CREDIT_CARD -> account.cardNumber
                AccountType.LOAN, AccountType.ASSET -> {
                    val rate = account.interestRate
                    if (rate != 0.0 && rate.isFinite()) interestRate = rate
                    null
                }
                else -> null
            }?.trim()?.ifEmpty { null }

        return AccountModel(
            id = account.uuid,
            name = account.accountName,
            fullName = account.fullAccountName,
            type = account.accountType.toAccountKind(),
            currencyCode = curr.idString,
            decimalPlaces = curr.decimalPlaces,
            parentId = parentId,
            inactive = account.accountIsInactive,
            hidden = account.hideOnHomePage,
            balance = curr.getDoubleValue(rawBalance),
            balanceBase = base.getDoubleValue(balanceBaseRaw),
            totalBalance = curr.getDoubleValue(recursiveBalanceRaw),
            totalBalanceBase = base.getDoubleValue(recursiveBalanceBaseRaw),
            baseCurrencyCode = base.idString,
            asOfDate = effectiveDate.toIsoDateString(),
            clearedOnly = clearedOnly,
            ticker = ticker,
            accountNumber = accountNumber,
            notes = notes,
            interestRate = interestRate,
            shares = if (account.accountType == AccountType.SECURITY) rawBalance else null,
            dataQuality = dataQuality,
        )
    }

    private fun getSafeBalance(
        book: AccountBook,
        account: Account,
        dateInt: Int,
        useLiveBalance: Boolean,
        clearedOnly: Boolean,
    ): Long {
        if (useLiveBalance) return account.balance
        val b = AccountUtil.getBalanceAsOfDate(book, account, dateInt, clearedOnly)
        return if (b == Long.MIN_VALUE) 0L else b
    }

    private fun calculateRecursiveBalanceBase(
        book: AccountBook,
        root: Account,
        dateInt: Int,
        useLiveBalance: Boolean,
        clearedOnly: Boolean,
        base: CurrencyType,
    ): Long {
        val balance = getSafeBalance(book, root, dateInt, useLiveBalance, clearedOnly)
        var totalBase = CurrencyUtil.convertValue(balance, root.currencyType, base, dateInt)
        for (sub in root.subAccounts) {
            totalBase += calculateRecursiveBalanceBase(book, sub, dateInt, useLiveBalance, clearedOnly, base)
        }
        return totalBase
    }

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
        val book = accountBookSupplier() ?: return emptyList()
        val afterDateInt = afterDate.toMoneydanceDateInt()
        val beforeDateInt = beforeDate?.toMoneydanceDateInt()

        val parentTxns: Sequence<ParentTxn> =
            if (accountId != null) {
                val account =
                    book.getAccountByUUID(accountId)
                        ?: book.rootAccount.descendantsAndSelf().firstOrNull { it.uuid == accountId }
                        ?: return emptyList()
                if (includeSubaccounts) {
                    val allowedIds = account.descendantsAndSelf().map { it.uuid }.toSet()
                    val endDate = beforeDateInt ?: 99991231
                    val search = TxnUtil.getSearch(DateRange(afterDateInt, endDate))
                    book.transactionSet
                        .getTransactions(search)
                        .asSequence()
                        .filterIsInstance<ParentTxn>()
                        .filter { it.account.uuid in allowedIds }
                } else {
                    book.transactionSet
                        .getTransactionsForAccount(account)
                        .asSequence()
                        .filterIsInstance<ParentTxn>()
                }
            } else {
                val endDate = beforeDateInt ?: 99991231
                val search = TxnUtil.getSearch(DateRange(afterDateInt, endDate))
                book.transactionSet
                    .getTransactions(search)
                    .asSequence()
                    .filterIsInstance<ParentTxn>()
            }

        val includeTagsNorm = MoneydanceAnalytics.normalizeTagSet(includeTags)
        val excludeTagsNorm = MoneydanceAnalytics.normalizeTagSet(excludeTags)

        val filtered =
            parentTxns
                .filter { it.dateInt >= afterDateInt && (beforeDateInt == null || it.dateInt <= beforeDateInt) }
                .let { txns ->
                    if (description != null) {
                        txns.filter { it.description.contains(description, ignoreCase = true) }
                    } else {
                        txns
                    }
                }.let { txns ->
                    if (categoryId != null) {
                        txns.filter { txn ->
                            txn.account.uuid == categoryId ||
                                txn.splits.any { it.account.uuid == categoryId }
                        }
                    } else {
                        txns
                    }
                }.let { txns ->
                    if (isUnconfirmed != null) {
                        txns.filter { txn ->
                            val unconfirmed = txn.isNew || txn.splits.any { it.isNew }
                            unconfirmed == isUnconfirmed
                        }
                    } else {
                        txns
                    }
                }.let { txns ->
                    if (includeTagsNorm != null || excludeTagsNorm != null) {
                        txns.filter { txn ->
                            val txnTags = mutableSetOf<String>()
                            txn.keywords.orEmpty().forEach { kw ->
                                val t = kw.trim().lowercase()
                                if (t.isNotEmpty()) txnTags.add(t)
                            }
                            for (split in txn.splits) {
                                split.keywords.orEmpty().forEach { kw ->
                                    val t = kw.trim().lowercase()
                                    if (t.isNotEmpty()) txnTags.add(t)
                                }
                            }
                            val passesInclude = includeTagsNorm == null || txnTags.any { it in includeTagsNorm }
                            val passesExclude = excludeTagsNorm == null || txnTags.none { it in excludeTagsNorm }
                            passesInclude && passesExclude
                        }
                    } else {
                        txns
                    }
                }

        val effectiveLimit = limit ?: if (accountId == null) DEFAULT_CROSS_ACCOUNT_TXN_LIMIT else null
        val ordered =
            if (accountId == null || effectiveLimit != null) {
                filtered.sortedByDescending { it.dateInt }
            } else {
                filtered
            }

        return ordered
            .let { seq -> if (effectiveLimit != null) seq.take(effectiveLimit) else seq }
            .map(::toTransactionModel)
            .toList()
    }

    override fun createTransactions(transactions: List<TransactionModel>) {
        val book = accountBookSupplier() ?: return
        val accountMap = book.rootAccount.descendantsAndSelf().associateBy { it.uuid }

        for (txnModel in transactions) {
            val account = accountMap[txnModel.accountId] ?: continue
            val dateInt = txnModel.date.toMoneydanceDateInt()
            val taxDateInt = txnModel.taxDate?.toMoneydanceDateInt() ?: dateInt
            val statusByte = txnModel.status?.toByteStatus() ?: AbstractTxn.STATUS_UNRECONCILED

            val pTxn =
                ParentTxn.makeParentTxn(
                    book,
                    dateInt,
                    taxDateInt,
                    -1L,
                    txnModel.checkNumber ?: "",
                    account,
                    txnModel.description,
                    txnModel.memo ?: "",
                    -1L,
                    statusByte,
                )

            val effectiveSplits =
                txnModel.splits
                    ?: listOfNotNull(
                        txnModel.categoryId?.let {
                            SplitModel(
                                categoryId = it,
                                amount = txnModel.amount,
                                memo = txnModel.memo,
                                tags = txnModel.tags,
                            )
                        },
                    )

            if (txnModel.investAction != null && account.accountType == AccountType.INVESTMENT) {
                val investFields = InvestFields()
                // setFieldStatus configures the InvestFields flags (hasSecurity, hasXfrAcct, etc)
                // for the given action, but also populates defaults (like "Bills") that we
                // want to override with our own candidates.
                investFields.setFieldStatus(txnModel.investAction, pTxn)
                investFields.security = null
                investFields.xfrAcct = null
                investFields.category = null
                investFields.feeAcct = null

                investFields.date = dateInt
                investFields.taxDate = taxDateInt
                investFields.shares = txnModel.shares ?: 0L
                // Moneydance stores price as the reciprocal: shares per currency unit.
                investFields.price = txnModel.price ?: 0.0
                investFields.amount = txnModel.amount
                investFields.memo = txnModel.memo ?: ""

                // Map candidate accounts (from splits and category_id) to the appropriate investment fields.
                val candidateAccounts = effectiveSplits.mapNotNull { accountMap[it.categoryId] }

                for (acct in candidateAccounts) {
                    when {
                        investFields.hasSecurity && investFields.security == null && acct.accountType == AccountType.SECURITY -> {
                            investFields.security = acct
                        }

                        investFields.hasXfrAcct && investFields.xfrAcct == null -> {
                            investFields.xfrAcct = acct
                        }

                        investFields.hasCategory && investFields.category == null -> {
                            investFields.category = acct
                        }
                    }
                }

                // Fallback for BANK transactions to ensure the transfer account is set.
                if (txnModel.investAction == InvestTxnType.BANK && investFields.xfrAcct == null) {
                    investFields.xfrAcct = candidateAccounts.firstOrNull()
                }

                investFields.storeFields(pTxn)
            } else {
                for (splitModel in effectiveSplits) {
                    val category = accountMap[splitModel.categoryId] ?: continue
                    val sTxn =
                        SplitTxn.makeSplitTxn(
                            pTxn,
                            -splitModel.amount,
                            -splitModel.amount,
                            1.0,
                            category,
                            splitModel.memo ?: "",
                            -1L,
                            statusByte,
                        )
                    pTxn.addSplit(sTxn)
                }
            }

            book.transactionSet.addNewTxn(pTxn)
        }
    }

    override fun updateSecurityPrices(
        tickerOrId: String,
        prices: List<SecurityPriceModel>,
    ): UpdateSecurityPricesResult {
        val book = accountBookSupplier() ?: error("Account book is not available")
        val currencies = book.currencies

        val identifier = tickerOrId.trim()
        val security =
            currencies.getCurrencyByTickerSymbol(identifier)
                ?: currencies.getCurrencyByTickerSymbol(identifier.uppercase())
                ?: currencies.getCurrencyByUUID(identifier)
                ?: currencies.getCurrencyByName(identifier)
                ?: currencies.allCurrencies.firstOrNull {
                    it.currencyType == CurrencyType.Type.SECURITY &&
                        (
                            it.tickerSymbol.equals(identifier, ignoreCase = true) ||
                                it.name.equals(identifier, ignoreCase = true) ||
                                it.idString.equals(identifier, ignoreCase = true)
                        )
                }
                ?: error("Security not found for identifier: '$tickerOrId'")

        if (security.currencyType != CurrencyType.Type.SECURITY) {
            error("Currency '$tickerOrId' (${security.name}) is not a security")
        }

        val relativeCurrency = security.relativeCurrency ?: currencies.baseType
        val sortedPrices = prices.sortedBy { it.date }
        var latestSnapshot: CurrencySnapshot? = null

        for (priceModel in sortedPrices) {
            val dateInt = priceModel.date.toMoneydanceDateInt()
            val effectivePrice = priceModel.effectivePrice
            require(effectivePrice > 0.0) {
                "Price for date ${priceModel.date} must be greater than 0, got $effectivePrice"
            }

            val rate = 1.0 / Util.safeRate(effectivePrice)
            val snapshot = security.setSnapshotInt(dateInt, rate, relativeCurrency)

            priceModel.volume?.let { snapshot.dailyVolume = it }
            priceModel.high?.let {
                require(it > 0.0) { "High price must be positive on ${priceModel.date}" }
                snapshot.setDailyHigh(1.0 / Util.safeRate(it), relativeCurrency)
            }
            priceModel.low?.let {
                require(it > 0.0) { "Low price must be positive on ${priceModel.date}" }
                snapshot.setDailyLow(1.0 / Util.safeRate(it), relativeCurrency)
            }

            snapshot.syncItem()

            if (latestSnapshot == null || dateInt >= latestSnapshot.dateInt) {
                latestSnapshot = snapshot
            }
        }

        latestSnapshot?.let { latest ->
            val dateMs = Util.convertIntDateToLong(latest.dateInt).time
            if (dateMs >= security.getLongParameter("price_date", 0L)) {
                security.setRate(latest.rate, relativeCurrency)
                security.setParameter("price_date", dateMs)
                security.syncItem()
            }
        }

        currencies.fireCurrencyTableModified()

        val currentPrice =
            latestSnapshot?.let { if (it.rate > 0.0) 1.0 / it.rate else null }
                ?: security.getRate(relativeCurrency).let { if (it > 0.0) 1.0 / it else null }

        return UpdateSecurityPricesResult(
            ticker = security.tickerSymbol ?: security.idString,
            securityId = security.uuid,
            securityName = security.name,
            updatedCount = sortedPrices.size,
            firstDate = sortedPrices.firstOrNull()?.date,
            lastDate = sortedPrices.lastOrNull()?.date,
            currentPrice = currentPrice,
        )
    }

    override fun getNetWorth(
        asOfDateInt: Int?,
        balanceType: String,
        ignoreNetWorthFlags: Boolean,
        excludeChildrenOfExcludedParents: Boolean,
    ): NetWorthModel {
        val book = accountBookSupplier() ?: error("No Moneydance data file is currently open")
        val base = book.currencies.baseType
        val normalizedBalanceType = if (balanceType.equals("normal", ignoreCase = true)) "normal" else "current"
        val mdBalanceType =
            if (normalizedBalanceType == "normal") Account.BalanceType.NORMAL else Account.BalanceType.CURRENT

        val totalMinorUnits =
            calculateNetWorthViaEngine(
                book = book,
                base = base,
                asOfDateInt = asOfDateInt,
                balanceType = mdBalanceType,
                ignoreNetWorthFlags = ignoreNetWorthFlags,
                excludeChildrenOfExcludedParents = excludeChildrenOfExcludedParents,
            ) ?: calculateNetWorthFallback(
                book = book,
                base = base,
                asOfDateInt = asOfDateInt,
                balanceType = mdBalanceType,
                ignoreNetWorthFlags = ignoreNetWorthFlags,
                excludeChildrenOfExcludedParents = excludeChildrenOfExcludedParents,
            )

        val netWorthDecimal = base.getDoubleValue(totalMinorUnits)
        val formatted = String.format(Locale.US, "%.${base.decimalPlaces}f", netWorthDecimal)

        return NetWorthModel(
            date = asOfDateInt?.toIsoDateString() ?: "current",
            netWorth = netWorthDecimal,
            netWorthFormatted = formatted,
            currency = base.idString,
            balanceType = normalizedBalanceType,
            ignoreNetWorthFlags = ignoreNetWorthFlags,
            excludeChildrenOfExcludedParents = excludeChildrenOfExcludedParents,
        )
    }

    /**
     * Uses Moneydance 2024+'s built-in NetWorthCalculator via reflection so compilation stays
     * compatible with moneydance-devkit-5.1 while matching Moneydance's exact desktop calculation.
     */
    private fun calculateNetWorthViaEngine(
        book: AccountBook,
        base: CurrencyType,
        asOfDateInt: Int?,
        balanceType: Account.BalanceType,
        ignoreNetWorthFlags: Boolean,
        excludeChildrenOfExcludedParents: Boolean,
    ): Long? {
        return try {
            val calcClass = Class.forName("com.infinitekind.moneydance.model.NetWorthCalculator")
            val ctor = calcClass.getConstructor(AccountBook::class.java, CurrencyType::class.java)
            val calc = ctor.newInstance(book, base)

            if (asOfDateInt != null && asOfDateInt > 0) {
                calcClass.getMethod("setAsOfDate", Int::class.javaObjectType).invoke(calc, asOfDateInt)
            }
            calcClass.getMethod("setBalanceType", Account.BalanceType::class.java).invoke(calc, balanceType)
            calcClass
                .getMethod("setIgnoreAccountSpecificNetWorthFlags", Boolean::class.javaPrimitiveType)
                .invoke(calc, ignoreNetWorthFlags)
            calcClass
                .getMethod("setExcludeChildrenOfExcludedParents", Boolean::class.javaPrimitiveType)
                .invoke(calc, excludeChildrenOfExcludedParents)

            val total = calcClass.getMethod("calculateTotal").invoke(calc) as? TotalAmount
            total?.convertToCurrency(base)?.amount ?: 0L
        } catch (_: ClassNotFoundException) {
            null
        } catch (_: NoSuchMethodException) {
            null
        }
    }

    private fun calculateNetWorthFallback(
        book: AccountBook,
        base: CurrencyType,
        asOfDateInt: Int?,
        balanceType: Account.BalanceType,
        ignoreNetWorthFlags: Boolean,
        excludeChildrenOfExcludedParents: Boolean,
    ): Long {
        val effectiveDate = asOfDateInt ?: todayDateInt()
        var total = 0L

        fun traverse(account: Account) {
            val isRoot = account.accountType == AccountType.ROOT
            val isBalanceAcct = account.accountType in accountTypes
            val included = isRoot || ignoreNetWorthFlags || MoneydanceAnalytics.isIncludedInNetWorth(account)

            if (!isRoot && !included && excludeChildrenOfExcludedParents) {
                return
            }

            if (isBalanceAcct && included) {
                val raw =
                    if (asOfDateInt != null) {
                        val b = AccountUtil.getBalanceAsOfDate(book, account, effectiveDate, false)
                        if (b == Long.MIN_VALUE) 0L else b
                    } else {
                        account.getBalance(balanceType)
                    }
                total += CurrencyUtil.convertValue(raw, account.currencyType, base, effectiveDate)
            }

            for (sub in account.subAccounts) {
                traverse(sub)
            }
        }

        traverse(book.rootAccount)
        return total
    }

    override fun getCurrencies(asOfDateInt: Int?): CurrenciesResponseModel {
        val book = accountBookSupplier() ?: error("No Moneydance data file is currently open")
        val table = book.currencies
        val base = table.baseType
        val effectiveDate = asOfDateInt ?: todayDateInt()

        val currencies =
            table.allCurrencies
                .filter { it.currencyType == CurrencyType.Type.CURRENCY }
                .map { curr ->
                    val rateToBase =
                        if (curr == base) {
                            1.0
                        } else {
                            safeInverseRate(curr.getRelativeRate(effectiveDate))
                        }
                    CurrencyModel(
                        id = curr.idString,
                        code = curr.idString,
                        name = curr.name,
                        decimalPlaces = curr.decimalPlaces,
                        rateToBase = rateToBase,
                        isBase = curr == base,
                    )
                }.sortedBy { it.code }

        return CurrenciesResponseModel(
            baseCurrency = base.idString,
            asOfDate = effectiveDate.toIsoDateString(),
            currencies = currencies,
        )
    }

    override fun getInvestments(
        asOfDateInt: Int?,
        accountId: String?,
        includeZeroBalance: Boolean,
    ): InvestmentsResponseModel {
        val book = accountBookSupplier() ?: error("No Moneydance data file is currently open")
        val base = book.currencies.baseType
        val effectiveDate = asOfDateInt ?: todayDateInt()
        val useLiveBalance = asOfDateInt == null

        val allowedAccountIds: Set<String>? =
            if (accountId != null) {
                val target =
                    book.getAccountByUUID(accountId)
                        ?: book.rootAccount.descendantsAndSelf().firstOrNull { it.uuid == accountId }
                if (target != null) target.descendantsAndSelf().map { it.uuid }.toSet() else setOf(accountId)
            } else {
                null
            }

        val securityAccounts =
            book.rootAccount
                .descendantsAndSelf()
                .filter { it.accountType == AccountType.SECURITY }
                .toList()
        var totalPortfolioValueBaseRaw = 0L

        val investments =
            securityAccounts.mapNotNull { acct ->
                if (allowedAccountIds != null && acct.uuid !in allowedAccountIds) {
                    return@mapNotNull null
                }
                val sharesRaw = getSafeBalance(book, acct, effectiveDate, useLiveBalance, clearedOnly = false)
                if (!includeZeroBalance && sharesRaw == 0L) {
                    return@mapNotNull null
                }

                val security = acct.currencyType
                val currentPrice = safeInverseRate(security.getRelativeRate(effectiveDate))
                val valueBaseRaw = CurrencyUtil.convertValue(sharesRaw, security, base, effectiveDate)
                totalPortfolioValueBaseRaw += valueBaseRaw

                InvestmentModel(
                    accountId = acct.uuid,
                    parentAccountId = acct.parentAccount?.takeIf { it.accountType != AccountType.ROOT }?.uuid,
                    accountName = acct.fullAccountName,
                    securityId = security.idString,
                    ticker = security.tickerSymbol?.trim()?.ifEmpty { null },
                    securityName = security.name,
                    shares = security.getDoubleValue(sharesRaw),
                    sharesFormatted = security.formatSemiFancy(sharesRaw, '.'),
                    currentPrice = currentPrice,
                    totalValueBase = base.getDoubleValue(valueBaseRaw),
                    currency = base.idString,
                )
            }

        return InvestmentsResponseModel(
            asOfDate = effectiveDate.toIsoDateString(),
            baseCurrency = base.idString,
            totalValueBase = base.getDoubleValue(totalPortfolioValueBaseRaw),
            investments = investments,
        )
    }

    override fun getSecurityPrices(
        ticker: String?,
        securityId: String?,
        startDateInt: Int,
        endDateInt: Int,
    ): SecurityPricesResponseModel {
        val book = accountBookSupplier() ?: error("No Moneydance data file is currently open")
        if (ticker.isNullOrBlank() && securityId.isNullOrBlank()) {
            throw IllegalArgumentException("Either 'ticker' or 'security_id' must be provided")
        }

        val security =
            findSecurity(book, ticker, securityId)
                ?: throw IllegalArgumentException(
                    "Security not found for ticker=$ticker, security_id=$securityId",
                )
        val base = book.currencies.baseType

        val prices =
            security.snapshots
                .filter { it.dateInt in startDateInt..endDateInt }
                .sortedBy { it.dateInt }
                .map { snapshot ->
                    val rate = snapshot.rate
                    val price = safeInverseRate(rate)
                    val highRate = snapshot.dailyHigh
                    val lowRate = snapshot.dailyLow
                    val high = highRate.takeIf { it > 0.0 && it != rate }?.let(::safeInverseRate)
                    val low = lowRate.takeIf { it > 0.0 && it != rate }?.let(::safeInverseRate)
                    val volume = snapshot.dailyVolume.takeIf { it > 0L }

                    SecurityPricePointModel(
                        date = snapshot.dateInt.toIsoDateString(),
                        price = price,
                        high = high,
                        low = low,
                        volume = volume,
                    )
                }

        return SecurityPricesResponseModel(
            securityId = security.idString,
            ticker = security.tickerSymbol?.trim()?.ifEmpty { null },
            name = security.name,
            baseCurrency = base.idString,
            prices = prices,
        )
    }

    override fun getSecurityPerformance(
        ticker: String?,
        securityId: String?,
        accountId: String?,
    ): SecurityPerformanceModel {
        val book = accountBookSupplier() ?: error("No Moneydance data file is currently open")
        if (ticker.isNullOrBlank() && securityId.isNullOrBlank()) {
            throw IllegalArgumentException("Either 'ticker' or 'security_id' must be provided")
        }

        val security =
            findSecurity(book, ticker, securityId)
                ?: throw IllegalArgumentException(
                    "Security not found for ticker=$ticker, security_id=$securityId",
                )
        val base = book.currencies.baseType
        val today = todayDateInt()

        val searchRoot =
            if (accountId != null) {
                book.getAccountByUUID(accountId)
                    ?: book.rootAccount.descendantsAndSelf().firstOrNull { it.uuid == accountId }
            } else {
                book.rootAccount
            }
        val matchingAccounts =
            searchRoot
                ?.descendantsAndSelf()
                ?.filter { it.accountType == AccountType.SECURITY && security == it.currencyType }
                ?.toList()
                ?: emptyList()

        var totalSharesRaw = 0L
        var totalCostBasisBaseRaw = 0L
        var totalValueBaseRaw = 0L
        val transactions = mutableListOf<SecurityTransactionModel>()

        for (acct in matchingAccounts) {
            val shares = acct.balance
            totalSharesRaw += shares

            val nativeBasis = InvestUtil.getCostBasis(acct)
            val parentCurrency = acct.parentAccount?.currencyType ?: base
            totalCostBasisBaseRaw += CurrencyUtil.convertValue(nativeBasis, parentCurrency, base, today)
            totalValueBaseRaw += CurrencyUtil.convertValue(shares, security, base, today)

            for (txn in book.transactionSet.getTransactionsForAccount(acct)) {
                val txnPrice = safeInverseRate(security.getRelativeRate(txn.dateInt))
                val desc =
                    when (txn) {
                        is ParentTxn -> txn.description
                        is SplitTxn -> txn.parentTxn?.description ?: txn.description
                        else -> txn.description
                    } ?: ""
                transactions.add(
                    SecurityTransactionModel(
                        date = txn.dateInt.toIsoDateString(),
                        accountId = acct.uuid,
                        accountName = acct.fullAccountName,
                        description = desc,
                        shares = security.getDoubleValue(txn.value),
                        sharesFormatted = security.formatSemiFancy(txn.value, '.'),
                        price = txnPrice,
                    ),
                )
            }
        }

        transactions.sortBy { it.date }

        val currentPrice = safeInverseRate(security.getRelativeRate(today))
        val unrealizedGainBaseRaw = totalValueBaseRaw - totalCostBasisBaseRaw
        val roiPercent =
            if (totalCostBasisBaseRaw != 0L) {
                val rawRoi = (unrealizedGainBaseRaw.toDouble() / totalCostBasisBaseRaw.toDouble()) * 100.0
                if (rawRoi.isFinite()) Math.round(rawRoi * 100.0) / 100.0 else null
            } else {
                null
            }

        return SecurityPerformanceModel(
            securityId = security.idString,
            ticker = security.tickerSymbol?.trim()?.ifEmpty { null },
            name = security.name,
            baseCurrency = base.idString,
            totalShares = security.getDoubleValue(totalSharesRaw),
            totalSharesFormatted = security.formatSemiFancy(totalSharesRaw, '.'),
            currentPrice = currentPrice,
            currentValueBase = base.getDoubleValue(totalValueBaseRaw),
            costBasisBase = base.getDoubleValue(totalCostBasisBaseRaw),
            unrealizedGainBase = base.getDoubleValue(unrealizedGainBaseRaw),
            roiPercent = roiPercent,
            transactions = transactions,
        )
    }

    override fun listTags(
        minDateInt: Int?,
        maxDateInt: Int?,
    ): TagsResponseModel {
        val book = accountBookSupplier() ?: return TagsResponseModel(totalTags = 0, tags = emptyList())
        return MoneydanceAnalytics.listTags(book, minDateInt, maxDateInt)
    }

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
    ): SpendingTrendsResponseModel {
        val book = accountBookSupplier() ?: error("No Moneydance data file is currently open")
        return MoneydanceAnalytics.getSpendingTrends(
            book = book,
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
    }

    override fun getReminders(
        startDateInt: Int,
        endDateInt: Int,
        includeNotes: Boolean,
        includeExpired: Boolean,
        accountId: String?,
    ): RemindersResponseModel {
        val book = accountBookSupplier() ?: error("No Moneydance data file is currently open")
        return MoneydanceAnalytics.getReminders(
            book = book,
            startDateInt = startDateInt,
            endDateInt = endDateInt,
            includeNotes = includeNotes,
            includeExpired = includeExpired,
            accountId = accountId,
        )
    }

    override fun getNetWorthHistory(
        startDateInt: Int,
        endDateInt: Int,
        interval: String,
        accountIds: Set<String>?,
        includeAccounts: Boolean,
        clearedOnly: Boolean,
        ignoreNetWorthFlags: Boolean,
        excludeChildrenOfExcludedParents: Boolean,
    ): NetWorthHistoryResponseModel {
        val book = accountBookSupplier() ?: error("No Moneydance data file is currently open")
        return MoneydanceAnalytics.getNetWorthHistory(
            book = book,
            startDateInt = startDateInt,
            endDateInt = endDateInt,
            interval = interval,
            accountIds = accountIds,
            includeAccounts = includeAccounts,
            clearedOnly = clearedOnly,
            ignoreNetWorthFlags = ignoreNetWorthFlags,
            excludeChildrenOfExcludedParents = excludeChildrenOfExcludedParents,
        )
    }

    override fun getInvestmentIncome(
        startDateInt: Int,
        endDateInt: Int,
        granularity: String,
        accountIds: Set<String>?,
        includeRealizedGains: Boolean,
        includeTransactions: Boolean,
    ): InvestmentIncomeResponseModel {
        val book = accountBookSupplier() ?: error("No Moneydance data file is currently open")
        return MoneydanceAnalytics.getInvestmentIncome(
            book = book,
            startDateInt = startDateInt,
            endDateInt = endDateInt,
            granularity = granularity,
            accountIds = accountIds,
            includeRealizedGains = includeRealizedGains,
            includeTransactions = includeTransactions,
        )
    }

    override fun getAccountHierarchy(): AccountHierarchyNode? {
        val book = accountBookSupplier() ?: return null
        return buildHierarchyNode(book.rootAccount, skipCategories = true)
    }

    override fun getCategoryHierarchy(): List<AccountHierarchyNode> {
        val book = accountBookSupplier() ?: return emptyList()
        return book.rootAccount.subAccounts
            .filter { it.accountType == AccountType.INCOME || it.accountType == AccountType.EXPENSE }
            .map { buildHierarchyNode(it, skipCategories = false) }
    }

    override fun getSecurityMaster(): List<SecurityMasterEntry> {
        val book = accountBookSupplier() ?: return emptyList()
        val today = todayDateInt()
        return book.currencies.allCurrencies
            .filter { it.currencyType == CurrencyType.Type.SECURITY }
            .map { curr ->
                SecurityMasterEntry(
                    id = curr.idString,
                    ticker = curr.tickerSymbol?.trim()?.ifEmpty { null },
                    name = curr.name,
                    price = safeInverseRate(curr.getRelativeRate(today)),
                )
            }.sortedBy { it.ticker ?: it.name }
    }

    private fun buildHierarchyNode(
        account: Account,
        skipCategories: Boolean,
    ): AccountHierarchyNode {
        val children =
            account.subAccounts
                .filter { sub ->
                    !skipCategories || (sub.accountType != AccountType.INCOME && sub.accountType != AccountType.EXPENSE)
                }.map { buildHierarchyNode(it, skipCategories) }
                .ifEmpty { null }

        return AccountHierarchyNode(
            id = account.uuid,
            name = account.accountName,
            type = account.accountType.toAccountKind().name.lowercase(),
            children = children,
        )
    }

    private fun findSecurity(
        book: AccountBook,
        ticker: String?,
        securityId: String?,
    ): CurrencyType? {
        val table = book.currencies
        if (!securityId.isNullOrBlank()) {
            table.getCurrencyByUUID(securityId)?.let { return it }
            table.getCurrencyByIDString(securityId)?.let { return it }
        }
        if (!ticker.isNullOrBlank()) {
            table.allCurrencies
                .firstOrNull {
                    it.currencyType == CurrencyType.Type.SECURITY &&
                        ticker.equals(it.tickerSymbol, ignoreCase = true)
                }?.let { return it }
            table.allCurrencies
                .firstOrNull { ticker.equals(it.tickerSymbol, ignoreCase = true) }
                ?.let { return it }
        }
        return null
    }

    private fun safeInverseRate(rate: Double): Double {
        if (!rate.isFinite() || rate <= 0.0) return 0.0
        val inv = 1.0 / rate
        return if (inv.isFinite()) inv else 0.0
    }

    private fun toTransactionModel(txn: ParentTxn): TransactionModel {
        val tags = txn.keywords.toList().ifEmpty { null }
        val taxDate =
            if (txn.taxDateInt != txn.dateInt) txn.taxDateInt.toLocalDate() else null
        val splits = txn.splits.map(::toSplitModel)

        var shares: Long? = null
        var price: Double? = null
        var investAction: InvestTxnType? = null
        var amount = txn.value

        if (txn.account.accountType == AccountType.INVESTMENT) {
            val investFields = InvestFields()
            investFields.setFieldStatus(txn)
            if (investFields.txnType != null) {
                shares = investFields.shares
                price = investFields.price
                investAction = investFields.txnType
                amount = investFields.amount
            }
        }

        val isUnconfirmed = txn.isNew || txn.splits.any { it.isNew }
        val downloaded = txn.wasDownloaded() || txn.splits.any { it.wasDownloaded() }
        val fiTxnId =
            txn.getFiTxnId(0)?.ifBlank { null }
                ?: txn.getFiTxnId(1)?.ifBlank { null }
                ?: txn.splits.firstNotNullOfOrNull { split ->
                    split.getFiTxnId(0)?.ifBlank { null } ?: split.getFiTxnId(1)?.ifBlank { null }
                }

        return TransactionModel(
            id = txn.uuid,
            date = txn.dateInt.toLocalDate(),
            taxDate = taxDate,
            description = txn.description,
            accountId = txn.account.uuid,
            accountName = txn.account.fullAccountName,
            amount = amount,
            status = txn.status.toTransactionStatus(),
            memo = txn.memo?.ifEmpty { null },
            checkNumber = txn.checkNumber?.ifEmpty { null },
            tags = tags,
            attachments = null,
            categoryId = null,
            splits = splits.ifEmpty { null },
            shares = shares,
            price = price,
            investAction = investAction,
            isUnconfirmed = isUnconfirmed,
            downloaded = downloaded,
            fiTxnId = fiTxnId,
        )
    }

    private fun toSplitModel(split: SplitTxn): SplitModel {
        val tags = split.keywords.toList().ifEmpty { null }
        return SplitModel(
            categoryId = split.account.uuid,
            categoryName = split.account.fullAccountName,
            amount = split.value,
            memo = split.description?.ifEmpty { null },
            tags = tags,
        )
    }

    companion object {
        private const val DEFAULT_CROSS_ACCOUNT_TXN_LIMIT = 5000
    }
}

private fun AccountKind.toAccountType(): AccountType =
    when (this) {
        AccountKind.BANK -> AccountType.BANK
        AccountKind.CREDIT_CARD -> AccountType.CREDIT_CARD
        AccountKind.INVESTMENT -> AccountType.INVESTMENT
        AccountKind.SECURITY -> AccountType.SECURITY
        AccountKind.ASSET -> AccountType.ASSET
        AccountKind.LIABILITY -> AccountType.LIABILITY
        AccountKind.LOAN -> AccountType.LOAN
        AccountKind.EXPENSE -> AccountType.EXPENSE
        AccountKind.INCOME -> AccountType.INCOME
        AccountKind.ROOT -> AccountType.ROOT
    }

private fun AccountType.toAccountKind(): AccountKind =
    when (this) {
        AccountType.BANK -> AccountKind.BANK
        AccountType.CREDIT_CARD -> AccountKind.CREDIT_CARD
        AccountType.INVESTMENT -> AccountKind.INVESTMENT
        AccountType.SECURITY -> AccountKind.SECURITY
        AccountType.ASSET -> AccountKind.ASSET
        AccountType.LIABILITY -> AccountKind.LIABILITY
        AccountType.LOAN -> AccountKind.LOAN
        AccountType.EXPENSE -> AccountKind.EXPENSE
        AccountType.INCOME -> AccountKind.INCOME
        AccountType.ROOT -> AccountKind.ROOT
    }

private fun TransactionStatus.toByteStatus(): Byte =
    when (this) {
        TransactionStatus.CLEARED -> AbstractTxn.STATUS_CLEARED
        TransactionStatus.RECONCILING -> AbstractTxn.STATUS_RECONCILING
        TransactionStatus.UNRECONCILED -> AbstractTxn.STATUS_UNRECONCILED
    }

private fun Byte.toTransactionStatus(): TransactionStatus? =
    when (this) {
        AbstractTxn.STATUS_CLEARED -> TransactionStatus.CLEARED
        AbstractTxn.STATUS_RECONCILING -> TransactionStatus.RECONCILING
        AbstractTxn.STATUS_UNRECONCILED -> TransactionStatus.UNRECONCILED
        else -> null
    }

private val ParentTxn.splits: List<SplitTxn>
    get() = (0 until splitCount).map(::getSplit)

private fun Account.descendantsAndSelf(): List<Account> {
    val result = mutableListOf<Account>()

    fun visit(account: Account) {
        result.add(account)
        for (sub in account.subAccounts) {
            visit(sub)
        }
    }
    visit(this)
    return result
}
