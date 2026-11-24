package com.moneydance.modules.features.moneylens

import com.infinitekind.moneydance.model.Account
import com.infinitekind.moneydance.model.Account.AccountType
import com.infinitekind.moneydance.model.AccountBook
import com.infinitekind.moneydance.model.AccountUtil
import com.infinitekind.moneydance.model.CurrencyType
import com.infinitekind.moneydance.model.CurrencyUtil
import com.infinitekind.moneydance.model.DateRange
import com.infinitekind.moneydance.model.InvestFields
import com.infinitekind.moneydance.model.InvestTxnType
import com.infinitekind.moneydance.model.InvestUtil
import com.infinitekind.moneydance.model.ParentTxn
import com.infinitekind.moneydance.model.Reminder
import com.infinitekind.moneydance.model.SplitTxn
import com.infinitekind.moneydance.model.TxnUtil
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.Calendar
import java.util.GregorianCalendar
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.round

internal object MoneydanceAnalytics {
    private val balanceAccountTypes =
        setOf(
            AccountType.BANK,
            AccountType.CREDIT_CARD,
            AccountType.INVESTMENT,
            AccountType.SECURITY,
            AccountType.ASSET,
            AccountType.LIABILITY,
            AccountType.LOAN,
        )

    private val assetAccountTypes =
        setOf(
            AccountType.BANK,
            AccountType.INVESTMENT,
            AccountType.SECURITY,
            AccountType.ASSET,
        )

    private val liabilityAccountTypes =
        setOf(
            AccountType.CREDIT_CARD,
            AccountType.LIABILITY,
            AccountType.LOAN,
        )

    private const val MAX_REMINDER_FORECAST_DAYS = 1830L // ~5 years
    private const val MAX_HISTORY_POINTS = 1000

    fun listTags(
        book: AccountBook,
        minDateInt: Int?,
        maxDateInt: Int?,
    ): TagsResponseModel {
        class TagStats(
            val displayName: String,
            var count: Int = 0,
            var minDate: Int = Int.MAX_VALUE,
            var maxDate: Int = Int.MIN_VALUE,
        )

        val statsByLower = linkedMapOf<String, TagStats>()
        val txns =
            if (minDateInt != null || maxDateInt != null) {
                val start = minDateInt ?: 19000101
                val end = maxDateInt ?: 99991231
                book.transactionSet.getTransactions(TxnUtil.getSearch(DateRange(start, end)))
            } else {
                book.transactionSet.allTxns
            }

        for (txn in txns) {
            if (txn !is ParentTxn) continue
            val d = txn.dateInt
            if (minDateInt != null && d < minDateInt) continue
            if (maxDateInt != null && d > maxDateInt) continue

            val seenInTxn = linkedMapOf<String, String>()
            for (raw in txn.keywords.orEmpty()) {
                val trimmed = raw.trim()
                if (trimmed.isNotEmpty()) {
                    seenInTxn.putIfAbsent(trimmed.lowercase(), trimmed)
                }
            }
            for (i in 0 until txn.splitCount) {
                for (raw in txn.getSplit(i).keywords.orEmpty()) {
                    val trimmed = raw.trim()
                    if (trimmed.isNotEmpty()) {
                        seenInTxn.putIfAbsent(trimmed.lowercase(), trimmed)
                    }
                }
            }

            for ((lower, display) in seenInTxn) {
                val st = statsByLower.getOrPut(lower) { TagStats(display) }
                st.count++
                if (d < st.minDate) st.minDate = d
                if (d > st.maxDate) st.maxDate = d
            }
        }

        val summaries =
            statsByLower.values
                .sortedWith(compareByDescending<TagStats> { it.count }.thenBy { it.displayName.lowercase() })
                .map { st ->
                    TagSummaryModel(
                        tag = st.displayName,
                        transactionCount = st.count,
                        firstDate = if (st.minDate != Int.MAX_VALUE) st.minDate.toIsoDateString() else null,
                        lastDate = if (st.maxDate != Int.MIN_VALUE) st.maxDate.toIsoDateString() else null,
                    )
                }

        return TagsResponseModel(
            totalTags = summaries.size,
            tags = summaries,
        )
    }

    fun getSpendingTrends(
        book: AccountBook,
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
        require(startDateInt <= endDateInt) { "start_date ($startDateInt) must be <= end_date ($endDateInt)" }
        val normalizedGranularity =
            when (granularity.lowercase()) {
                "month", "quarter", "year", "total" -> granularity.lowercase()
                else -> throw IllegalArgumentException("Invalid granularity '$granularity'. Expected month, quarter, year, or total.")
            }
        val normalizedType =
            when (type.lowercase()) {
                "all", "expense", "income" -> type.lowercase()
                else -> throw IllegalArgumentException("Invalid type '$type'. Expected all, expense, or income.")
            }
        if (rollupDepth != null) {
            require(rollupDepth >= 1) { "rollup_depth must be >= 1" }
        }
        if (topNCategories != null) {
            require(topNCategories >= 1) { "top_n_categories must be >= 1" }
        }

        val base = book.currencies.baseType
        val startLocal = startDateInt.toLocalDate()
        val endLocal = endDateInt.toLocalDate()
        val allPeriodKeys = buildPeriodKeys(startLocal, endLocal, normalizedGranularity)
        val monthsCovered = computeMonthsCovered(startLocal, endLocal)

        val allowedCategoryIds = expandAccountIds(book, categoryIds)
        val allowedAccountIds = expandAccountIds(book, accountIds)
        val includeTagsNorm = normalizeTagSet(includeTags)
        val excludeTagsNorm = normalizeTagSet(excludeTags)

        class PeriodAcc(
            var incomeMinor: Long = 0L,
            var expenseMinor: Long = 0L,
            val txnIds: MutableSet<String> = mutableSetOf(),
        )

        class CategoryAcc(
            val categoryId: String,
            val categoryName: String,
            val topLevelCategory: String,
            val type: String,
            var totalMinor: Long = 0L,
            var txnCount: Int = 0,
            val byPeriodMinor: MutableMap<String, Long> = linkedMapOf(),
            val byYearMinor: MutableMap<Int, Long> = linkedMapOf(),
        )

        val periodAccs = linkedMapOf<String, PeriodAcc>()
        for (p in allPeriodKeys) {
            periodAccs[p] = PeriodAcc()
        }
        val yearAccs = sortedMapOf<Int, PeriodAcc>()
        for (y in startLocal.year..endLocal.year) {
            yearAccs[y] = PeriodAcc()
        }
        val categoryAccs = linkedMapOf<String, CategoryAcc>()
        val matchedParentTxnIds = mutableSetOf<String>()

        fun recordFlow(
            parentTxn: ParentTxn,
            category: Account,
            rawAmountInCategoryCurrency: Long,
            effectiveDateInt: Int,
            effectiveTagsLower: Set<String>,
        ) {
            val isExpense = category.accountType == AccountType.EXPENSE
            val isIncome = category.accountType == AccountType.INCOME
            if (!isExpense && !isIncome) return
            if (normalizedType == "expense" && !isExpense) return
            if (normalizedType == "income" && !isIncome) return
            if (allowedCategoryIds != null && category.uuid !in allowedCategoryIds) return
            if (includeTagsNorm != null && effectiveTagsLower.none { it in includeTagsNorm }) return
            if (excludeTagsNorm != null && effectiveTagsLower.any { it in excludeTagsNorm }) return

            val signedFlowMinor = if (isExpense) rawAmountInCategoryCurrency else -rawAmountInCategoryCurrency
            val baseMinor = CurrencyUtil.convertValue(signedFlowMinor, category.currencyType, base, parentTxn.dateInt)

            val bucketCategory = resolveRollupCategory(category, rollupDepth)
            val topLevel = resolveRollupCategory(category, 1).accountName
            val flowType = if (isExpense) "expense" else "income"
            val periodKey = periodKeyForDate(effectiveDateInt, normalizedGranularity)
            val year = effectiveDateInt / 10000

            val pAcc = periodAccs.getOrPut(periodKey) { PeriodAcc() }
            val yAcc = yearAccs.getOrPut(year) { PeriodAcc() }
            if (isExpense) {
                pAcc.expenseMinor += baseMinor
                yAcc.expenseMinor += baseMinor
            } else {
                pAcc.incomeMinor += baseMinor
                yAcc.incomeMinor += baseMinor
            }
            pAcc.txnIds.add(parentTxn.uuid)
            yAcc.txnIds.add(parentTxn.uuid)
            matchedParentTxnIds.add(parentTxn.uuid)

            val catKey = "${flowType}:${bucketCategory.uuid}"
            val cAcc =
                categoryAccs.getOrPut(catKey) {
                    CategoryAcc(
                        categoryId = bucketCategory.uuid,
                        categoryName = bucketCategory.fullAccountName,
                        topLevelCategory = topLevel,
                        type = flowType,
                    )
                }
            cAcc.totalMinor += baseMinor
            cAcc.txnCount++
            cAcc.byPeriodMinor[periodKey] = (cAcc.byPeriodMinor[periodKey] ?: 0L) + baseMinor
            cAcc.byYearMinor[year] = (cAcc.byYearMinor[year] ?: 0L) + baseMinor
        }

        val candidates =
            if (!useTaxDate) {
                book.transactionSet.getTransactions(TxnUtil.getSearch(DateRange(startDateInt, endDateInt)))
            } else {
                book.transactionSet.allTxns
            }

        for (txn in candidates) {
            if (txn !is ParentTxn) continue
            val effectiveDate = if (useTaxDate && txn.taxDateInt > 0) txn.taxDateInt else txn.dateInt
            if (effectiveDate !in startDateInt..endDateInt) continue

            if (!includeUnconfirmed) {
                val unconfirmed = txn.isNew || (0 until txn.splitCount).any { txn.getSplit(it).isNew }
                if (unconfirmed) continue
            }

            val parentTags =
                txn.keywords
                    .orEmpty()
                    .map { it.trim().lowercase() }
                    .filter { it.isNotEmpty() }

            val parentType = txn.account.accountType
            if (parentType == AccountType.EXPENSE || parentType == AccountType.INCOME) {
                // Transaction entered directly in a category register
                if (allowedAccountIds != null) {
                    val hasMatchingAccount =
                        (0 until txn.splitCount).any { txn.getSplit(it).account.uuid in allowedAccountIds }
                    if (!hasMatchingAccount) continue
                }
                val allTags = parentTags.toMutableSet()
                for (i in 0 until txn.splitCount) {
                    txn.getSplit(i).keywords.orEmpty().forEach { kw ->
                        val t = kw.trim().lowercase()
                        if (t.isNotEmpty()) allTags.add(t)
                    }
                }
                recordFlow(txn, txn.account, txn.value, effectiveDate, allTags)
            } else {
                if (allowedAccountIds != null && txn.account.uuid !in allowedAccountIds) continue
                for (i in 0 until txn.splitCount) {
                    val split = txn.getSplit(i)
                    val splitType = split.account.accountType
                    if (splitType != AccountType.EXPENSE && splitType != AccountType.INCOME) continue

                    val splitTags = parentTags.toMutableSet()
                    split.keywords.orEmpty().forEach { kw ->
                        val t = kw.trim().lowercase()
                        if (t.isNotEmpty()) splitTags.add(t)
                    }
                    recordFlow(txn, split.account, split.value, effectiveDate, splitTags)
                }
            }
        }

        val totalIncomeMinor = periodAccs.values.sumOf { it.incomeMinor }
        val totalExpenseMinor = periodAccs.values.sumOf { it.expenseMinor }
        val netMinor = totalIncomeMinor - totalExpenseMinor

        val totalIncome = base.toRoundedDouble(totalIncomeMinor)
        val totalExpense = base.toRoundedDouble(totalExpenseMinor)
        val netCashFlow = base.toRoundedDouble(netMinor)
        val savingsRate =
            if (totalIncomeMinor > 0L) {
                round2((netMinor.toDouble() / totalIncomeMinor.toDouble()) * 100.0)
            } else {
                null
            }

        val summary =
            SpendingTrendsSummaryModel(
                totalIncome = totalIncome,
                totalExpense = totalExpense,
                netCashFlow = netCashFlow,
                savingsRatePercent = savingsRate,
                avgMonthlyIncome = roundToDecimals(totalIncome / monthsCovered, base.decimalPlaces),
                avgMonthlyExpense = roundToDecimals(totalExpense / monthsCovered, base.decimalPlaces),
                avgMonthlyNet = roundToDecimals(netCashFlow / monthsCovered, base.decimalPlaces),
                transactionCount = matchedParentTxnIds.size,
            )

        val periods =
            allPeriodKeys.map { key ->
                val acc = periodAccs[key] ?: PeriodAcc()
                val inc = base.toRoundedDouble(acc.incomeMinor)
                val exp = base.toRoundedDouble(acc.expenseMinor)
                SpendingPeriodModel(
                    period = key,
                    income = inc,
                    expense = exp,
                    netCashFlow = base.toRoundedDouble(acc.incomeMinor - acc.expenseMinor),
                    transactionCount = acc.txnIds.size,
                )
            }

        val sortedYears = yearAccs.keys.toList()
        val yearlySummary =
            if (sortedYears.size >= 2) {
                var prevExpenseMinor: Long? = null
                var prevIncomeMinor: Long? = null
                sortedYears.map { yr ->
                    val acc = yearAccs[yr]!!
                    val expYoy = computePercentChange(prevExpenseMinor, acc.expenseMinor)
                    val incYoy = computePercentChange(prevIncomeMinor, acc.incomeMinor)
                    prevExpenseMinor = acc.expenseMinor
                    prevIncomeMinor = acc.incomeMinor
                    SpendingYearSummaryModel(
                        year = yr,
                        income = base.toRoundedDouble(acc.incomeMinor),
                        expense = base.toRoundedDouble(acc.expenseMinor),
                        netCashFlow = base.toRoundedDouble(acc.incomeMinor - acc.expenseMinor),
                        expenseYoyChangePercent = expYoy,
                        incomeYoyChangePercent = incYoy,
                        transactionCount = acc.txnIds.size,
                    )
                }
            } else {
                null
            }

        val lastTwoYears =
            if (sortedYears.size >= 2) {
                sortedYears[sortedYears.size - 2] to sortedYears[sortedYears.size - 1]
            } else {
                null
            }

        fun toCategoryModel(
            acc: CategoryAcc,
            typeTotalMinor: Long,
        ): SpendingCategoryTrendModel {
            val total = base.toRoundedDouble(acc.totalMinor)
            val periodValues = allPeriodKeys.map { k -> base.toRoundedDouble(acc.byPeriodMinor[k] ?: 0L) }
            val byPeriodNonZero = linkedMapOf<String, Double>()
            for (k in allPeriodKeys) {
                val m = acc.byPeriodMinor[k] ?: 0L
                if (m != 0L) {
                    byPeriodNonZero[k] = base.toRoundedDouble(m)
                }
            }
            val yoy =
                lastTwoYears?.let { (prevY, lastY) ->
                    computePercentChange(acc.byYearMinor[prevY] ?: 0L, acc.byYearMinor[lastY] ?: 0L)
                }
            val share =
                if (typeTotalMinor != 0L) {
                    round2((acc.totalMinor.toDouble() / typeTotalMinor.toDouble()) * 100.0)
                } else {
                    null
                }
            return SpendingCategoryTrendModel(
                categoryId = acc.categoryId,
                categoryName = acc.categoryName,
                topLevelCategory = acc.topLevelCategory,
                type = acc.type,
                total = total,
                monthlyAverage = roundToDecimals(total / monthsCovered, base.decimalPlaces),
                periodAverage = roundToDecimals(total / allPeriodKeys.size.coerceAtLeast(1), base.decimalPlaces),
                shareOfTypePercent = share,
                transactionCount = acc.txnCount,
                minPeriod = periodValues.minOrNull() ?: 0.0,
                maxPeriod = periodValues.maxOrNull() ?: 0.0,
                yoyChangePercent = yoy,
                byPeriod = byPeriodNonZero,
            )
        }

        fun applyTopN(
            items: List<CategoryAcc>,
            flowType: String,
            typeTotalMinor: Long,
        ): List<SpendingCategoryTrendModel> {
            val sorted = items.sortedByDescending { it.totalMinor }
            if (topNCategories == null || sorted.size <= topNCategories) {
                return sorted.map { toCategoryModel(it, typeTotalMinor) }
            }
            val kept = sorted.take(topNCategories)
            val rest = sorted.drop(topNCategories)
            val otherAcc =
                CategoryAcc(
                    categoryId = "__other_${flowType}__",
                    categoryName = "Other (${rest.size} categories)",
                    topLevelCategory = "Other",
                    type = flowType,
                )
            for (r in rest) {
                otherAcc.totalMinor += r.totalMinor
                otherAcc.txnCount += r.txnCount
                for ((p, v) in r.byPeriodMinor) {
                    otherAcc.byPeriodMinor[p] = (otherAcc.byPeriodMinor[p] ?: 0L) + v
                }
                for ((y, v) in r.byYearMinor) {
                    otherAcc.byYearMinor[y] = (otherAcc.byYearMinor[y] ?: 0L) + v
                }
            }
            return (kept + otherAcc).map { toCategoryModel(it, typeTotalMinor) }
        }

        val expenseCats =
            applyTopN(
                categoryAccs.values.filter { it.type == "expense" },
                "expense",
                totalExpenseMinor,
            )
        val incomeCats =
            applyTopN(
                categoryAccs.values.filter { it.type == "income" },
                "income",
                totalIncomeMinor,
            )

        return SpendingTrendsResponseModel(
            startDate = startDateInt.toIsoDateString(),
            endDate = endDateInt.toIsoDateString(),
            granularity = normalizedGranularity,
            baseCurrency = base.idString,
            periodCount = allPeriodKeys.size,
            monthsCovered = round2(monthsCovered),
            summary = summary,
            periods = periods,
            yearlySummary = yearlySummary,
            categories = expenseCats + incomeCats,
        )
    }

    fun getReminders(
        book: AccountBook,
        startDateInt: Int,
        endDateInt: Int,
        includeNotes: Boolean,
        includeExpired: Boolean,
        accountId: String?,
    ): RemindersResponseModel {
        require(startDateInt <= endDateInt) { "start_date ($startDateInt) must be <= end_date ($endDateInt)" }
        val startLocal = startDateInt.toLocalDate()
        val endLocal = endDateInt.toLocalDate()
        val daysSpan = ChronoUnit.DAYS.between(startLocal, endLocal)
        require(daysSpan <= MAX_REMINDER_FORECAST_DAYS) {
            "Forecast window ($daysSpan days) exceeds maximum of $MAX_REMINDER_FORECAST_DAYS days (~5 years)"
        }

        val base = book.currencies.baseType
        val today = todayDateInt()
        val allowedAccountIds = expandAccountIds(book, accountId?.let { setOf(it) })
        val allReminders = book.reminders?.allReminders.orEmpty()

        var totalProjectedIncomeMinor = 0L
        var totalProjectedExpenseMinor = 0L
        var totalProjectedTransferMinor = 0L
        var txnReminderCount = 0
        var noteReminderCount = 0

        class CatForecastAcc(
            val categoryId: String,
            val categoryName: String,
            val type: String,
            var totalMinor: Long = 0L,
            var occurrences: Int = 0,
        )
        val categoryForecasts = linkedMapOf<String, CatForecastAcc>()
        val resultReminders = mutableListOf<ReminderModel>()

        val cal = GregorianCalendar()
        cal.set(Calendar.HOUR_OF_DAY, 12)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)

        for (r in allReminders) {
            val txn = r.transaction
            val isTxnReminder = r.reminderType == Reminder.Type.TRANSACTION || txn != null
            if (!isTxnReminder && !includeNotes) continue

            val lastDateInt = r.lastDateInt
            val isExpired = lastDateInt > 0 && lastDateInt < startDateInt
            if (isExpired && !includeExpired) continue

            if (allowedAccountIds != null) {
                if (txn == null) continue
                val matchesAccount =
                    txn.account.uuid in allowedAccountIds ||
                        (0 until txn.splitCount).any { txn.getSplit(it).account.uuid in allowedAccountIds }
                if (!matchesAccount) continue
            }

            // Enumerate occurrences within [startLocal, endLocal]
            val upcomingDates = mutableListOf<String>()
            var cur = startLocal
            while (!cur.isAfter(endLocal)) {
                val curInt = cur.toMoneydanceDateInt()
                if (curInt >= r.initialDateInt && (lastDateInt <= 0 || curInt <= lastDateInt)) {
                    cal.set(Calendar.YEAR, cur.year)
                    cal.set(Calendar.MONTH, cur.monthValue - 1)
                    cal.set(Calendar.DAY_OF_MONTH, cur.dayOfMonth)
                    if (runCatching { r.occursOnDate(cal) }.getOrDefault(false)) {
                        upcomingDates.add(curInt.toIsoDateString())
                    }
                }
                cur = cur.plusDays(1)
            }

            val nextOcc = runCatching { r.getNextOccurance(endDateInt) }.getOrDefault(0)
            val nextDueDate =
                when {
                    nextOcc > 0 -> nextOcc.toIsoDateString()
                    upcomingDates.isNotEmpty() -> upcomingDates.first()
                    else -> null
                }

            val occurrences = upcomingDates.size
            val lastAck = r.dateAcknowledgedInt.takeIf { it > 0 }?.toIsoDateString()

            if (isTxnReminder && txn != null) {
                txnReminderCount++
                val acct = txn.account
                val acctCurr = acct.currencyType
                val amountNative = acctCurr.toRoundedDouble(txn.value)
                val amountBaseMinor = CurrencyUtil.convertValue(txn.value, acctCurr, base, today)
                val amountBase = base.toRoundedDouble(amountBaseMinor)

                val splits = mutableListOf<ReminderSplitModel>()
                var hasExpense = false
                var hasIncome = false
                var hasTransfer = false

                for (i in 0 until txn.splitCount) {
                    val split = txn.getSplit(i)
                    val sAcct = split.account
                    val sType = sAcct.accountType
                    val splitTypeStr =
                        when (sType) {
                            AccountType.EXPENSE -> {
                                hasExpense = true
                                "expense"
                            }
                            AccountType.INCOME -> {
                                hasIncome = true
                                "income"
                            }
                            else -> {
                                hasTransfer = true
                                "transfer"
                            }
                        }

                    val splitFlowMinor =
                        when (sType) {
                            AccountType.EXPENSE -> split.value
                            AccountType.INCOME -> -split.value
                            else -> abs(split.value)
                        }
                    val splitBaseMinor = CurrencyUtil.convertValue(splitFlowMinor, sAcct.currencyType, base, today)
                    splits.add(
                        ReminderSplitModel(
                            categoryId = sAcct.uuid,
                            categoryName = sAcct.fullAccountName,
                            categoryType = splitTypeStr,
                            amountBase = base.toRoundedDouble(splitBaseMinor),
                            memo = split.description?.trim()?.ifEmpty { null },
                        ),
                    )

                    if (occurrences > 0) {
                        val projMinor = splitBaseMinor * occurrences
                        when (sType) {
                            AccountType.EXPENSE -> totalProjectedExpenseMinor += projMinor
                            AccountType.INCOME -> totalProjectedIncomeMinor += projMinor
                            else -> totalProjectedTransferMinor += projMinor
                        }
                        val key = "${splitTypeStr}:${sAcct.uuid}"
                        val fAcc =
                            categoryForecasts.getOrPut(key) {
                                CatForecastAcc(sAcct.uuid, sAcct.fullAccountName, splitTypeStr)
                            }
                        fAcc.totalMinor += projMinor
                        fAcc.occurrences += occurrences
                    }
                }

                val flowType =
                    when {
                        listOf(hasExpense, hasIncome, hasTransfer).count { it } > 1 -> "mixed"
                        hasExpense -> "expense"
                        hasIncome -> "income"
                        hasTransfer -> "transfer"
                        amountBaseMinor < 0L -> "expense"
                        amountBaseMinor > 0L -> "income"
                        else -> "transfer"
                    }

                resultReminders.add(
                    ReminderModel(
                        id = r.uuid ?: r.id.toString(),
                        description = r.description.orEmpty().ifBlank { txn.description.orEmpty() },
                        reminderType = "transaction",
                        memo = r.memo?.trim()?.ifEmpty { null } ?: txn.memo?.trim()?.ifEmpty { null },
                        schedule = describeReminderSchedule(r),
                        initialDate = r.initialDateInt.toIsoDateString(),
                        lastDate = lastDateInt.takeIf { it > 0 }?.toIsoDateString(),
                        lastAcknowledgedDate = lastAck,
                        nextDueDate = nextDueDate,
                        autoCommitDays = r.autoCommitDays,
                        isLoanReminder = r.isLoanReminder,
                        accountId = acct.uuid,
                        accountName = acct.fullAccountName,
                        currencyCode = acctCurr.idString,
                        amountNative = amountNative,
                        amountBase = amountBase,
                        flowType = flowType,
                        splits = splits.ifEmpty { null },
                        occurrencesInWindow = occurrences,
                        upcomingDates = upcomingDates,
                        projectedTotalBase = base.toRoundedDouble(amountBaseMinor * occurrences),
                    ),
                )
            } else {
                noteReminderCount++
                resultReminders.add(
                    ReminderModel(
                        id = r.uuid ?: r.id.toString(),
                        description = r.description.orEmpty(),
                        reminderType = "note",
                        memo = r.memo?.trim()?.ifEmpty { null },
                        schedule = describeReminderSchedule(r),
                        initialDate = r.initialDateInt.toIsoDateString(),
                        lastDate = lastDateInt.takeIf { it > 0 }?.toIsoDateString(),
                        lastAcknowledgedDate = lastAck,
                        nextDueDate = nextDueDate,
                        autoCommitDays = r.autoCommitDays,
                        isLoanReminder = r.isLoanReminder,
                        occurrencesInWindow = occurrences,
                        upcomingDates = upcomingDates,
                    ),
                )
            }
        }

        resultReminders.sortWith(compareBy<ReminderModel> { it.nextDueDate ?: "9999-99-99" }.thenBy { it.description })

        val byCategory =
            categoryForecasts.values
                .sortedWith(compareBy<CatForecastAcc> { it.type }.thenByDescending { it.totalMinor })
                .map { acc ->
                    ReminderCategoryForecastModel(
                        categoryId = acc.categoryId,
                        categoryName = acc.categoryName,
                        type = acc.type,
                        projectedTotalBase = base.toRoundedDouble(acc.totalMinor),
                        occurrencesInWindow = acc.occurrences,
                    )
                }

        val summary =
            RemindersSummaryModel(
                totalReminders = resultReminders.size,
                transactionReminders = txnReminderCount,
                noteReminders = noteReminderCount,
                projectedIncomeTotal = base.toRoundedDouble(totalProjectedIncomeMinor),
                projectedExpenseTotal = base.toRoundedDouble(totalProjectedExpenseMinor),
                projectedTransferTotal = base.toRoundedDouble(totalProjectedTransferMinor),
                projectedNetCashFlow = base.toRoundedDouble(totalProjectedIncomeMinor - totalProjectedExpenseMinor),
            )

        return RemindersResponseModel(
            startDate = startDateInt.toIsoDateString(),
            endDate = endDateInt.toIsoDateString(),
            baseCurrency = base.idString,
            summary = summary,
            byCategory = byCategory,
            reminders = resultReminders,
        )
    }

    fun getNetWorthHistory(
        book: AccountBook,
        startDateInt: Int,
        endDateInt: Int,
        interval: String,
        accountIds: Set<String>?,
        includeAccounts: Boolean,
        clearedOnly: Boolean,
        ignoreNetWorthFlags: Boolean,
        excludeChildrenOfExcludedParents: Boolean,
    ): NetWorthHistoryResponseModel {
        require(startDateInt <= endDateInt) { "start_date ($startDateInt) must be <= end_date ($endDateInt)" }
        val normalizedInterval =
            when (interval.lowercase()) {
                "week", "month", "quarter", "year" -> interval.lowercase()
                else -> throw IllegalArgumentException("Invalid interval '$interval'. Expected week, month, quarter, or year.")
            }

        val base = book.currencies.baseType
        val dates = generateSampleDates(startDateInt.toLocalDate(), endDateInt.toLocalDate(), normalizedInterval)
        val datesIntArray = dates.toIntArray()
        val dateIsoStrings = dates.map { it.toIsoDateString() }

        val allowedAccountIds = expandAccountIds(book, accountIds)
        val accounts = mutableListOf<Account>()

        fun traverse(account: Account) {
            val isRoot = account.accountType == AccountType.ROOT
            val isBalanceAcct = account.accountType in balanceAccountTypes
            val includedByFlag =
                isRoot || allowedAccountIds != null || ignoreNetWorthFlags || isIncludedInNetWorth(account)

            if (!isRoot && !includedByFlag && excludeChildrenOfExcludedParents) {
                return
            }

            if (isBalanceAcct && includedByFlag) {
                if (allowedAccountIds == null || account.uuid in allowedAccountIds) {
                    accounts.add(account)
                }
            }
            for (sub in account.subAccounts) {
                traverse(sub)
            }
        }
        traverse(book.rootAccount)

        val n = dates.size
        val netWorthByIdx = LongArray(n)
        val assetsByIdx = LongArray(n)
        val liabilitiesByIdx = LongArray(n)
        val byTypeByIdx = Array(n) { linkedMapOf<String, Long>() }
        val emitAccounts = includeAccounts || accountIds != null
        val accountSeries = if (emitAccounts) mutableListOf<AccountBalanceSeriesModel>() else null

        for (acct in accounts) {
            val rawBalances =
                runCatching { AccountUtil.getBalancesAsOfDates(book, acct, datesIntArray, clearedOnly) }
                    .getOrElse {
                        LongArray(n) { idx ->
                            AccountUtil.getBalanceAsOfDate(book, acct, datesIntArray[idx], clearedOnly)
                        }
                    }

            val curr = acct.currencyType
            val bucketType =
                when (acct.accountType) {
                    AccountType.SECURITY -> "investment"
                    else -> accountTypeString(acct.accountType)
                }
            val isAsset = acct.accountType in assetAccountTypes
            val isLiability = acct.accountType in liabilityAccountTypes
            val perDateMap = if (emitAccounts) linkedMapOf<String, Double>() else null

            for (i in 0 until n) {
                val raw = rawBalances[i].let { if (it == Long.MIN_VALUE) 0L else it }
                val baseMinor = CurrencyUtil.convertValue(raw, curr, base, datesIntArray[i])
                netWorthByIdx[i] += baseMinor
                if (isAsset) {
                    assetsByIdx[i] += baseMinor
                } else if (isLiability) {
                    liabilitiesByIdx[i] += baseMinor
                }
                byTypeByIdx[i][bucketType] = (byTypeByIdx[i][bucketType] ?: 0L) + baseMinor
                perDateMap?.set(dateIsoStrings[i], base.toRoundedDouble(baseMinor))
            }

            if (accountSeries != null && perDateMap != null) {
                accountSeries.add(
                    AccountBalanceSeriesModel(
                        accountId = acct.uuid,
                        accountName = acct.fullAccountName,
                        type = accountTypeString(acct.accountType),
                        balances = perDateMap,
                    ),
                )
            }
        }

        val points =
            (0 until n).map { i ->
                val byTypeDouble = linkedMapOf<String, Double>()
                for ((k, v) in byTypeByIdx[i].entries.sortedBy { it.key }) {
                    byTypeDouble[k] = base.toRoundedDouble(v)
                }
                NetWorthHistoryPointModel(
                    date = dateIsoStrings[i],
                    netWorth = base.toRoundedDouble(netWorthByIdx[i]),
                    assetsTotal = base.toRoundedDouble(assetsByIdx[i]),
                    liabilitiesTotal = base.toRoundedDouble(liabilitiesByIdx[i]),
                    byType = byTypeDouble,
                )
            }

        val startNwMinor = netWorthByIdx.first()
        val endNwMinor = netWorthByIdx.last()
        var minIdx = 0
        var maxIdx = 0
        for (i in 1 until n) {
            if (netWorthByIdx[i] < netWorthByIdx[minIdx]) minIdx = i
            if (netWorthByIdx[i] > netWorthByIdx[maxIdx]) maxIdx = i
        }

        val summary =
            NetWorthHistorySummaryModel(
                pointCount = n,
                startNetWorth = base.toRoundedDouble(startNwMinor),
                endNetWorth = base.toRoundedDouble(endNwMinor),
                absoluteChange = base.toRoundedDouble(endNwMinor - startNwMinor),
                percentChange = computePercentChange(startNwMinor, endNwMinor),
                minNetWorth = base.toRoundedDouble(netWorthByIdx[minIdx]),
                minDate = dateIsoStrings[minIdx],
                maxNetWorth = base.toRoundedDouble(netWorthByIdx[maxIdx]),
                maxDate = dateIsoStrings[maxIdx],
            )

        return NetWorthHistoryResponseModel(
            startDate = startDateInt.toIsoDateString(),
            endDate = endDateInt.toIsoDateString(),
            interval = normalizedInterval,
            baseCurrency = base.idString,
            summary = summary,
            points = points,
            accounts = accountSeries,
        )
    }

    fun getInvestmentIncome(
        book: AccountBook,
        startDateInt: Int,
        endDateInt: Int,
        granularity: String,
        accountIds: Set<String>?,
        includeRealizedGains: Boolean,
        includeTransactions: Boolean,
    ): InvestmentIncomeResponseModel {
        require(startDateInt <= endDateInt) { "start_date ($startDateInt) must be <= end_date ($endDateInt)" }
        val normalizedGranularity =
            when (granularity.lowercase()) {
                "month", "quarter", "year", "total" -> granularity.lowercase()
                else -> throw IllegalArgumentException("Invalid granularity '$granularity'. Expected month, quarter, year, or total.")
            }

        val base = book.currencies.baseType
        val startLocal = startDateInt.toLocalDate()
        val endLocal = endDateInt.toLocalDate()
        val allPeriodKeys = buildPeriodKeys(startLocal, endLocal, normalizedGranularity)
        val allowedAccountIds = expandAccountIds(book, accountIds)

        val investAccounts =
            collectAccountsByType(book.rootAccount, setOf(AccountType.INVESTMENT))
                .filter { allowedAccountIds == null || it.uuid in allowedAccountIds }

        class BucketAcc(
            var divCashMinor: Long = 0L,
            var divReinvestMinor: Long = 0L,
            var miscIncMinor: Long = 0L,
            var invExpMinor: Long = 0L,
            var stGainMinor: Long = 0L,
            var ltGainMinor: Long = 0L,
        )

        class SecurityAcc(
            val securityId: String,
            val ticker: String?,
            val securityName: String,
            var divCashMinor: Long = 0L,
            var divReinvestMinor: Long = 0L,
            var miscIncMinor: Long = 0L,
            var stGainMinor: Long = 0L,
            var ltGainMinor: Long = 0L,
        )

        val periodAccs = linkedMapOf<String, BucketAcc>()
        for (p in allPeriodKeys) {
            periodAccs[p] = BucketAcc()
        }
        val accountAccs = linkedMapOf<String, Pair<Account, BucketAcc>>()
        val securityAccs = linkedMapOf<String, SecurityAcc>()
        val events = if (includeTransactions) mutableListOf<InvestmentIncomeEventModel>() else null
        val warnings = mutableListOf<String>()

        var totalDivCashMinor = 0L
        var totalDivReinvestMinor = 0L
        var totalMiscIncMinor = 0L
        var totalInvExpMinor = 0L
        var totalStGainMinor = 0L
        var totalLtGainMinor = 0L
        var totalProceedsMinor = 0L
        var totalCostBasisMinor = 0L
        var incomeEventCount = 0
        var saleEventCount = 0

        fun getSecAcc(secCurr: CurrencyType): SecurityAcc =
            securityAccs.getOrPut(secCurr.idString) {
                SecurityAcc(
                    securityId = secCurr.idString,
                    ticker = secCurr.tickerSymbol?.trim()?.ifEmpty { null },
                    securityName = secCurr.name,
                )
            }

        for (invAcct in investAccounts) {
            val invCurr = invAcct.currencyType
            val acctBucket = accountAccs.getOrPut(invAcct.uuid) { invAcct to BucketAcc() }.second

            // 1. Scan investment income & expense events on the investment account
            for (txn in book.transactionSet.getTransactionsForAccount(invAcct)) {
                if (txn !is ParentTxn) continue
                val d = txn.dateInt
                if (d !in startDateInt..endDateInt) continue

                val fields = InvestFields()
                fields.setFieldStatus(txn)
                val txnType = fields.txnType ?: continue

                val isDivCash = txnType == InvestTxnType.DIVIDEND || txnType == InvestTxnType.DIVIDENDXFR
                val isDivReinvest = txnType == InvestTxnType.DIVIDEND_REINVEST
                val isMiscInc = txnType == InvestTxnType.MISCINC
                val isMiscExp = txnType == InvestTxnType.MISCEXP
                if (!isDivCash && !isDivReinvest && !isMiscInc && !isMiscExp) continue

                val periodKey = periodKeyForDate(d, normalizedGranularity)
                val pBucket = periodAccs.getOrPut(periodKey) { BucketAcc() }
                val secCurr = fields.security?.currencyType

                if (isMiscExp) {
                    val rawExp =
                        when {
                            fields.amount != 0L -> abs(fields.amount)
                            else -> TxnUtil.getExpensePart(txn)?.let { abs(it.value) } ?: abs(txn.value)
                        }
                    val expBaseMinor = CurrencyUtil.convertValue(rawExp, invCurr, base, d)
                    totalInvExpMinor += expBaseMinor
                    pBucket.invExpMinor += expBaseMinor
                    acctBucket.invExpMinor += expBaseMinor
                    incomeEventCount++

                    events?.add(
                        InvestmentIncomeEventModel(
                            date = d.toIsoDateString(),
                            accountId = invAcct.uuid,
                            accountName = invAcct.fullAccountName,
                            eventType = "misc_expense",
                            securityId = secCurr?.idString,
                            ticker = secCurr?.tickerSymbol?.trim()?.ifEmpty { null },
                            securityName = secCurr?.name,
                            description = txn.description.orEmpty(),
                            amountBase = -base.toRoundedDouble(expBaseMinor),
                        ),
                    )
                } else {
                    val rawAmt =
                        when {
                            fields.amount != 0L -> abs(fields.amount)
                            else -> TxnUtil.getIncomePart(txn)?.let { -it.value } ?: txn.value
                        }
                    val amtBaseMinor = CurrencyUtil.convertValue(rawAmt, invCurr, base, d)
                    val feeBaseMinor =
                        if (fields.fee != 0L) {
                            CurrencyUtil.convertValue(abs(fields.fee), invCurr, base, d)
                        } else {
                            0L
                        }
                    incomeEventCount++

                    when {
                        isDivCash -> {
                            totalDivCashMinor += amtBaseMinor
                            pBucket.divCashMinor += amtBaseMinor
                            acctBucket.divCashMinor += amtBaseMinor
                            secCurr?.let { getSecAcc(it).divCashMinor += amtBaseMinor }
                        }
                        isDivReinvest -> {
                            totalDivReinvestMinor += amtBaseMinor
                            pBucket.divReinvestMinor += amtBaseMinor
                            acctBucket.divReinvestMinor += amtBaseMinor
                            secCurr?.let { getSecAcc(it).divReinvestMinor += amtBaseMinor }
                        }
                        isMiscInc -> {
                            totalMiscIncMinor += amtBaseMinor
                            pBucket.miscIncMinor += amtBaseMinor
                            acctBucket.miscIncMinor += amtBaseMinor
                            secCurr?.let { getSecAcc(it).miscIncMinor += amtBaseMinor }
                        }
                    }

                    if (feeBaseMinor > 0L) {
                        totalInvExpMinor += feeBaseMinor
                        pBucket.invExpMinor += feeBaseMinor
                        acctBucket.invExpMinor += feeBaseMinor
                    }

                    events?.add(
                        InvestmentIncomeEventModel(
                            date = d.toIsoDateString(),
                            accountId = invAcct.uuid,
                            accountName = invAcct.fullAccountName,
                            eventType =
                                when {
                                    isDivCash -> "dividend"
                                    isDivReinvest -> "dividend_reinvest"
                                    else -> "misc_income"
                                },
                            securityId = secCurr?.idString,
                            ticker = secCurr?.tickerSymbol?.trim()?.ifEmpty { null },
                            securityName = secCurr?.name,
                            description = txn.description.orEmpty(),
                            amountBase = base.toRoundedDouble(amtBaseMinor),
                        ),
                    )
                }
            }

            // 2. Realized capital gains across security sub-accounts
            if (includeRealizedGains) {
                val secSubAccounts = invAcct.subAccounts.filter { it.accountType == AccountType.SECURITY }
                for (secAcct in secSubAccounts) {
                    val secCurr = secAcct.currencyType
                    val buyList = runCatching { InvestUtil.buildBuyTransactionList(secAcct) }.getOrNull()

                    val saleSplits =
                        book.transactionSet
                            .getTransactionsForAccount(secAcct)
                            .filterIsInstance<SplitTxn>()
                            .filter { split ->
                                val parent = split.parentTxn ?: return@filter false
                                if (parent.dateInt > endDateInt) return@filter false
                                val fields = InvestFields()
                                fields.setFieldStatus(parent)
                                fields.txnType != null && InvestUtil.isSaleTransaction(fields.txnType)
                            }.sortedWith(compareBy<SplitTxn> { it.dateInt }.thenBy { it.parentTxn?.uuid ?: "" })

                    for (saleSplit in saleSplits) {
                        val parent = saleSplit.parentTxn ?: continue
                        val d = parent.dateInt
                        val capGain =
                            if (buyList != null) {
                                runCatching { InvestUtil.getCostBasisCapGain(secAcct, buyList, saleSplit) }.getOrNull()
                            } else {
                                null
                            }

                        // Must process earlier sales to keep buyList FIFO state accurate,
                        // but only emit & aggregate sales within [startDateInt, endDateInt].
                        if (d < startDateInt) continue

                        val fields = InvestFields()
                        fields.setFieldStatus(parent)
                        val grossNative =
                            when {
                                fields.amount != 0L -> abs(fields.amount)
                                else -> abs(saleSplit.parentAmount)
                            }
                        val feeNative = abs(fields.fee)
                        val netProceedsNative = (grossNative - feeNative).coerceAtLeast(0L)
                        val proceedsBaseMinor = CurrencyUtil.convertValue(netProceedsNative, invCurr, base, d)
                        totalProceedsMinor += proceedsBaseMinor
                        saleEventCount++

                        val periodKey = periodKeyForDate(d, normalizedGranularity)
                        val pBucket = periodAccs.getOrPut(periodKey) { BucketAcc() }

                        if (capGain != null && capGain.isValid) {
                            val stBasisNative = abs(capGain.shortTermBasis)
                            val ltBasisNative = abs(capGain.longTermBasis)
                            val totalBasisNative = abs(capGain.basis).takeIf { it > 0L } ?: (stBasisNative + ltBasisNative)
                            val stShares = abs(capGain.shortTermShares)
                            val ltShares = abs(capGain.longTermShares)
                            val totalShares = stShares + ltShares

                            val stProceedsNative: Long
                            val ltProceedsNative: Long
                            when {
                                totalShares > 0L -> {
                                    stProceedsNative = round(netProceedsNative.toDouble() * stShares.toDouble() / totalShares.toDouble()).toLong()
                                    ltProceedsNative = netProceedsNative - stProceedsNative
                                }
                                stBasisNative > 0L && ltBasisNative == 0L -> {
                                    stProceedsNative = netProceedsNative
                                    ltProceedsNative = 0L
                                }
                                else -> {
                                    stProceedsNative = 0L
                                    ltProceedsNative = netProceedsNative
                                }
                            }

                            val stGainNative = stProceedsNative - stBasisNative
                            val ltGainNative = ltProceedsNative - ltBasisNative

                            val basisBaseMinor = CurrencyUtil.convertValue(totalBasisNative, invCurr, base, d)
                            val stGainBaseMinor = CurrencyUtil.convertValue(stGainNative, invCurr, base, d)
                            val ltGainBaseMinor = CurrencyUtil.convertValue(ltGainNative, invCurr, base, d)

                            totalCostBasisMinor += basisBaseMinor
                            totalStGainMinor += stGainBaseMinor
                            totalLtGainMinor += ltGainBaseMinor

                            pBucket.stGainMinor += stGainBaseMinor
                            pBucket.ltGainMinor += ltGainBaseMinor
                            acctBucket.stGainMinor += stGainBaseMinor
                            acctBucket.ltGainMinor += ltGainBaseMinor
                            val sAcc = getSecAcc(secCurr)
                            sAcc.stGainMinor += stGainBaseMinor
                            sAcc.ltGainMinor += ltGainBaseMinor

                            events?.add(
                                InvestmentIncomeEventModel(
                                    date = d.toIsoDateString(),
                                    accountId = invAcct.uuid,
                                    accountName = invAcct.fullAccountName,
                                    eventType = "realized_gain",
                                    securityId = secCurr.idString,
                                    ticker = secCurr.tickerSymbol?.trim()?.ifEmpty { null },
                                    securityName = secCurr.name,
                                    description = parent.description.orEmpty(),
                                    proceedsBase = base.toRoundedDouble(proceedsBaseMinor),
                                    costBasisBase = base.toRoundedDouble(basisBaseMinor),
                                    shortTermGainBase = base.toRoundedDouble(stGainBaseMinor),
                                    longTermGainBase = base.toRoundedDouble(ltGainBaseMinor),
                                    realizedGainBase = base.toRoundedDouble(stGainBaseMinor + ltGainBaseMinor),
                                ),
                            )
                        } else {
                            val warnMsg =
                                "Cost basis unavailable for sale of ${secCurr.tickerSymbol ?: secCurr.name} on ${d.toIsoDateString()}" +
                                    (capGain?.errorMessageKey?.let { " ($it)" } ?: "")
                            warnings.add(warnMsg)
                            events?.add(
                                InvestmentIncomeEventModel(
                                    date = d.toIsoDateString(),
                                    accountId = invAcct.uuid,
                                    accountName = invAcct.fullAccountName,
                                    eventType = "realized_gain",
                                    securityId = secCurr.idString,
                                    ticker = secCurr.tickerSymbol?.trim()?.ifEmpty { null },
                                    securityName = secCurr.name,
                                    description = parent.description.orEmpty(),
                                    proceedsBase = base.toRoundedDouble(proceedsBaseMinor),
                                    warning = warnMsg,
                                ),
                            )
                        }
                    }
                }
            }
        }

        val totalDividendsMinor = totalDivCashMinor + totalDivReinvestMinor
        val netInvIncomeMinor = totalDividendsMinor + totalMiscIncMinor - totalInvExpMinor
        val totalRealizedGainMinor = totalStGainMinor + totalLtGainMinor

        val summary =
            InvestmentIncomeSummaryModel(
                dividendsCash = base.toRoundedDouble(totalDivCashMinor),
                dividendsReinvested = base.toRoundedDouble(totalDivReinvestMinor),
                totalDividends = base.toRoundedDouble(totalDividendsMinor),
                miscIncome = base.toRoundedDouble(totalMiscIncMinor),
                investmentExpenses = base.toRoundedDouble(totalInvExpMinor),
                netInvestmentIncome = base.toRoundedDouble(netInvIncomeMinor),
                realizedShortTermGain = base.toRoundedDouble(totalStGainMinor),
                realizedLongTermGain = base.toRoundedDouble(totalLtGainMinor),
                realizedTotalGain = base.toRoundedDouble(totalRealizedGainMinor),
                totalProceeds = base.toRoundedDouble(totalProceedsMinor),
                totalCostBasis = base.toRoundedDouble(totalCostBasisMinor),
                totalTaxableInvestmentReturn = base.toRoundedDouble(netInvIncomeMinor + totalRealizedGainMinor),
                incomeEventCount = incomeEventCount,
                saleEventCount = saleEventCount,
                warnings = warnings.ifEmpty { null },
            )

        val periods =
            allPeriodKeys.map { key ->
                val b = periodAccs[key] ?: BucketAcc()
                val netInc = b.divCashMinor + b.divReinvestMinor + b.miscIncMinor - b.invExpMinor
                InvestmentIncomePeriodModel(
                    period = key,
                    dividendsCash = base.toRoundedDouble(b.divCashMinor),
                    dividendsReinvested = base.toRoundedDouble(b.divReinvestMinor),
                    miscIncome = base.toRoundedDouble(b.miscIncMinor),
                    investmentExpenses = base.toRoundedDouble(b.invExpMinor),
                    netInvestmentIncome = base.toRoundedDouble(netInc),
                    realizedShortTermGain = base.toRoundedDouble(b.stGainMinor),
                    realizedLongTermGain = base.toRoundedDouble(b.ltGainMinor),
                    realizedTotalGain = base.toRoundedDouble(b.stGainMinor + b.ltGainMinor),
                )
            }

        val byAccount =
            accountAccs.values
                .filter { (_, b) ->
                    b.divCashMinor != 0L || b.divReinvestMinor != 0L || b.miscIncMinor != 0L ||
                        b.invExpMinor != 0L || b.stGainMinor != 0L || b.ltGainMinor != 0L
                }.map { (acct, b) ->
                    val netInc = b.divCashMinor + b.divReinvestMinor + b.miscIncMinor - b.invExpMinor
                    InvestmentIncomeAccountModel(
                        accountId = acct.uuid,
                        accountName = acct.fullAccountName,
                        dividendsCash = base.toRoundedDouble(b.divCashMinor),
                        dividendsReinvested = base.toRoundedDouble(b.divReinvestMinor),
                        miscIncome = base.toRoundedDouble(b.miscIncMinor),
                        investmentExpenses = base.toRoundedDouble(b.invExpMinor),
                        netInvestmentIncome = base.toRoundedDouble(netInc),
                        realizedShortTermGain = base.toRoundedDouble(b.stGainMinor),
                        realizedLongTermGain = base.toRoundedDouble(b.ltGainMinor),
                        realizedTotalGain = base.toRoundedDouble(b.stGainMinor + b.ltGainMinor),
                    )
                }.sortedByDescending { it.netInvestmentIncome + it.realizedTotalGain }

        val bySecurity =
            securityAccs.values
                .map { s ->
                    InvestmentIncomeSecurityModel(
                        securityId = s.securityId,
                        ticker = s.ticker,
                        securityName = s.securityName,
                        dividendsCash = base.toRoundedDouble(s.divCashMinor),
                        dividendsReinvested = base.toRoundedDouble(s.divReinvestMinor),
                        miscIncome = base.toRoundedDouble(s.miscIncMinor),
                        realizedShortTermGain = base.toRoundedDouble(s.stGainMinor),
                        realizedLongTermGain = base.toRoundedDouble(s.ltGainMinor),
                        realizedTotalGain = base.toRoundedDouble(s.stGainMinor + s.ltGainMinor),
                    )
                }.sortedByDescending {
                    it.dividendsCash + it.dividendsReinvested + it.miscIncome + it.realizedTotalGain
                }

        events?.sortBy { it.date }

        return InvestmentIncomeResponseModel(
            startDate = startDateInt.toIsoDateString(),
            endDate = endDateInt.toIsoDateString(),
            granularity = normalizedGranularity,
            baseCurrency = base.idString,
            summary = summary,
            periods = periods,
            byAccount = byAccount,
            bySecurity = bySecurity,
            events = events,
        )
    }

    internal fun isIncludedInNetWorth(account: Account): Boolean {
        // Moneydance 2024+ renamed shouldBeIncludedInNetWorth() to getIncludeInNetWorth()
        return runCatching {
            Account::class.java.getMethod("getIncludeInNetWorth").invoke(account) as Boolean
        }.recoverCatching {
            Account::class.java.getMethod("shouldBeIncludedInNetWorth").invoke(account) as Boolean
        }.getOrDefault(true)
    }

    internal fun normalizeTagSet(tags: Set<String>?): Set<String>? =
        tags
            ?.map { it.trim().lowercase() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            ?.ifEmpty { null }

    private fun expandAccountIds(
        book: AccountBook,
        ids: Set<String>?,
    ): Set<String>? {
        if (ids.isNullOrEmpty()) return null
        val expanded = mutableSetOf<String>()
        for (id in ids) {
            val target = book.getAccountByUUID(id) ?: findAccountByUuid(book.rootAccount, id)
            if (target != null) {
                collectDescendantUuids(target, expanded)
            } else {
                expanded.add(id)
            }
        }
        return expanded
    }

    private fun collectDescendantUuids(
        root: Account,
        out: MutableSet<String>,
    ) {
        out.add(root.uuid)
        for (sub in root.subAccounts) {
            collectDescendantUuids(sub, out)
        }
    }

    private fun findAccountByUuid(
        account: Account,
        uuid: String,
    ): Account? {
        if (account.uuid == uuid) return account
        return account.subAccounts.firstNotNullOfOrNull { findAccountByUuid(it, uuid) }
    }

    private fun collectAccountsByType(
        root: Account,
        allowed: Set<AccountType>,
    ): List<Account> {
        val result = mutableListOf<Account>()
        fun traverse(acct: Account) {
            if (acct.accountType in allowed) result.add(acct)
            for (sub in acct.subAccounts) traverse(sub)
        }
        traverse(root)
        return result
    }

    private fun resolveRollupCategory(
        category: Account,
        rollupDepth: Int?,
    ): Account {
        if (rollupDepth == null) return category
        val chain = mutableListOf<Account>()
        var cur: Account? = category
        while (cur != null && cur.accountType != AccountType.ROOT && cur.parentAccount != null) {
            chain.add(cur)
            cur = cur.parentAccount
        }
        chain.reverse() // index 0 = top-level category (depth 1)
        if (chain.isEmpty()) return category
        val idx = (rollupDepth - 1).coerceIn(0, chain.size - 1)
        return chain[idx]
    }

    private fun buildPeriodKeys(
        start: LocalDate,
        end: LocalDate,
        granularity: String,
    ): List<String> =
        when (granularity) {
            "total" -> listOf("total")
            "year" -> (start.year..end.year).map { it.toString() }
            "quarter" -> {
                val keys = mutableListOf<String>()
                var y = start.year
                var q = ((start.monthValue - 1) / 3) + 1
                val endY = end.year
                val endQ = ((end.monthValue - 1) / 3) + 1
                while (y < endY || (y == endY && q <= endQ)) {
                    keys.add("$y-Q$q")
                    q++
                    if (q > 4) {
                        q = 1
                        y++
                    }
                }
                keys
            }
            else -> { // month
                val keys = mutableListOf<String>()
                var ym = YearMonth.of(start.year, start.monthValue)
                val endYm = YearMonth.of(end.year, end.monthValue)
                while (!ym.isAfter(endYm)) {
                    keys.add(String.format("%04d-%02d", ym.year, ym.monthValue))
                    ym = ym.plusMonths(1)
                }
                keys
            }
        }

    private fun periodKeyForDate(
        dateInt: Int,
        granularity: String,
    ): String {
        val year = dateInt / 10000
        val month = (dateInt / 100) % 100
        return when (granularity) {
            "total" -> "total"
            "year" -> year.toString()
            "quarter" -> "$year-Q${((month - 1) / 3) + 1}"
            else -> String.format("%04d-%02d", year, month)
        }
    }

    private fun computeMonthsCovered(
        start: LocalDate,
        end: LocalDate,
    ): Double {
        val isFullMonthStart = start.dayOfMonth == 1
        val isFullMonthEnd = end.dayOfMonth == end.lengthOfMonth()
        if (isFullMonthStart && isFullMonthEnd) {
            return ((end.year - start.year) * 12 + (end.monthValue - start.monthValue) + 1).toDouble()
        }
        val days = ChronoUnit.DAYS.between(start, end) + 1
        return (days.toDouble() / 30.4375).coerceAtLeast(1.0 / 30.4375)
    }

    private fun generateSampleDates(
        start: LocalDate,
        end: LocalDate,
        interval: String,
    ): List<Int> {
        val result = linkedSetOf<Int>()
        when (interval) {
            "week" -> {
                var cur = start
                while (!cur.isAfter(end)) {
                    result.add(cur.toMoneydanceDateInt())
                    cur = cur.plusWeeks(1)
                }
                result.add(end.toMoneydanceDateInt())
            }
            "month" -> {
                var ym = YearMonth.of(start.year, start.monthValue)
                val endYm = YearMonth.of(end.year, end.monthValue)
                while (!ym.isAfter(endYm)) {
                    val monthEnd = ym.atEndOfMonth()
                    val clamped = if (monthEnd.isAfter(end)) end else monthEnd
                    if (!clamped.isBefore(start)) {
                        result.add(clamped.toMoneydanceDateInt())
                    }
                    ym = ym.plusMonths(1)
                }
                result.add(end.toMoneydanceDateInt())
            }
            "quarter" -> {
                var y = start.year
                var q = ((start.monthValue - 1) / 3) + 1
                val endY = end.year
                val endQ = ((end.monthValue - 1) / 3) + 1
                while (y < endY || (y == endY && q <= endQ)) {
                    val qEndMonth = q * 3
                    val qEnd = YearMonth.of(y, qEndMonth).atEndOfMonth()
                    val clamped = if (qEnd.isAfter(end)) end else qEnd
                    if (!clamped.isBefore(start)) {
                        result.add(clamped.toMoneydanceDateInt())
                    }
                    q++
                    if (q > 4) {
                        q = 1
                        y++
                    }
                }
                result.add(end.toMoneydanceDateInt())
            }
            "year" -> {
                for (y in start.year..end.year) {
                    val yEnd = LocalDate.of(y, 12, 31)
                    val clamped = if (yEnd.isAfter(end)) end else yEnd
                    if (!clamped.isBefore(start)) {
                        result.add(clamped.toMoneydanceDateInt())
                    }
                }
                result.add(end.toMoneydanceDateInt())
            }
        }
        val list = result.sorted()
        require(list.size <= MAX_HISTORY_POINTS) {
            "Requested range produces ${list.size} sample points (max $MAX_HISTORY_POINTS); use a coarser interval"
        }
        return list
    }

    private fun describeReminderSchedule(r: Reminder): String {
        val parts = mutableListOf<String>()
        if (r.repeatYearly) {
            parts.add("yearly")
        }
        val daily = r.repeatDaily
        if (daily > 0) {
            parts.add(if (daily == 1) "daily" else "every $daily days")
        }
        val monthlyDays = r.repeatMonthly?.filter { it > 0 }.orEmpty()
        if (monthlyDays.isNotEmpty()) {
            val freq =
                when (r.repeatMonthlyModifier) {
                    Reminder.MONTHLY_EVERY -> "monthly"
                    Reminder.MONTHLY_EVERY_OTHER -> "every 2 months"
                    Reminder.MONTHLY_EVERY_THIRD -> "quarterly"
                    Reminder.MONTHLY_EVERY_FOURTH -> "every 4 months"
                    Reminder.MONTHLY_EVERY_SIXTH -> "semi-annually"
                    else -> "monthly"
                }
            val dayLabels =
                monthlyDays.joinToString(", ") { d ->
                    if (d == Reminder.LAST_DAY_OF_MONTH) "last day" else "day $d"
                }
            parts.add("$freq ($dayLabels)")
        }
        val weeklyDays = r.repeatWeeklyDays?.filter { it in 1..7 }.orEmpty()
        if (weeklyDays.isNotEmpty()) {
            val freq =
                when (r.repeatWeeklyModifier) {
                    Reminder.WEEKLY_EVERY -> "weekly"
                    Reminder.WEEKLY_EVERY_FIRST -> "1st week of month"
                    Reminder.WEEKLY_EVERY_SECOND -> "2nd week of month"
                    Reminder.WEEKLY_EVERY_THIRD -> "3rd week of month"
                    Reminder.WEEKLY_EVERY_FOURTH -> "4th week of month"
                    Reminder.WEEKLY_EVERY_FIFTH -> "5th week of month"
                    Reminder.WEEKLY_EVERY_LAST -> "last week of month"
                    else -> "weekly"
                }
            val names =
                weeklyDays.joinToString(", ") { dow ->
                    when (dow) {
                        Calendar.SUNDAY -> "Sun"
                        Calendar.MONDAY -> "Mon"
                        Calendar.TUESDAY -> "Tue"
                        Calendar.WEDNESDAY -> "Wed"
                        Calendar.THURSDAY -> "Thu"
                        Calendar.FRIDAY -> "Fri"
                        Calendar.SATURDAY -> "Sat"
                        else -> dow.toString()
                    }
                }
            parts.add("$freq ($names)")
        }
        return if (parts.isEmpty()) "one-time" else parts.joinToString("; ")
    }

    private fun computePercentChange(
        previous: Long?,
        current: Long,
    ): Double? {
        if (previous == null || previous == 0L) return null
        val pct = ((current - previous).toDouble() / abs(previous).toDouble()) * 100.0
        return if (pct.isFinite()) round2(pct) else null
    }

    private fun CurrencyType.toRoundedDouble(minorUnits: Long): Double =
        roundToDecimals(getDoubleValue(minorUnits), decimalPlaces)

    private fun roundToDecimals(
        value: Double,
        decimals: Int,
    ): Double {
        if (!value.isFinite()) return 0.0
        val factor = 10.0.pow(decimals.coerceIn(0, 6))
        return round(value * factor) / factor
    }

    private fun round2(value: Double): Double = roundToDecimals(value, 2)

    private fun accountTypeString(type: AccountType): String =
        when (type) {
            AccountType.BANK -> "bank"
            AccountType.CREDIT_CARD -> "credit_card"
            AccountType.INVESTMENT -> "investment"
            AccountType.SECURITY -> "security"
            AccountType.ASSET -> "asset"
            AccountType.LIABILITY -> "liability"
            AccountType.LOAN -> "loan"
            AccountType.EXPENSE -> "expense"
            AccountType.INCOME -> "income"
            AccountType.ROOT -> "root"
        }
}
