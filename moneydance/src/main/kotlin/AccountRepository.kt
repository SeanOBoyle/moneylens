package com.moneydance.modules.features.moneylens

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.core.JsonGenerator
import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.databind.DeserializationContext
import com.fasterxml.jackson.databind.JsonDeserializer
import com.fasterxml.jackson.databind.JsonSerializer
import com.fasterxml.jackson.databind.PropertyNamingStrategies
import com.fasterxml.jackson.databind.SerializerProvider
import com.fasterxml.jackson.databind.annotation.JsonDeserialize
import com.fasterxml.jackson.databind.annotation.JsonNaming
import com.fasterxml.jackson.databind.annotation.JsonSerialize
import com.infinitekind.moneydance.model.InvestTxnType
import java.time.LocalDate

enum class AccountKind {
    @JsonProperty("bank")
    BANK,

    @JsonProperty("credit_card")
    CREDIT_CARD,

    @JsonProperty("investment")
    INVESTMENT,

    @JsonProperty("security")
    SECURITY,

    @JsonProperty("asset")
    ASSET,

    @JsonProperty("liability")
    LIABILITY,

    @JsonProperty("loan")
    LOAN,

    @JsonProperty("expense")
    EXPENSE,

    @JsonProperty("income")
    INCOME,

    @JsonProperty("root")
    ROOT,
}

enum class TransactionStatus {
    @JsonProperty("cleared")
    CLEARED,

    @JsonProperty("reconciling")
    RECONCILING,

    @JsonProperty("unreconciled")
    UNRECONCILED,
}

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class AccountModel(
    val id: String,
    val name: String,
    val fullName: String,
    val type: AccountKind,
    val currencyCode: String,
    val decimalPlaces: Int,
    val parentId: String?,
    val inactive: Boolean,
    val hidden: Boolean? = null,
    val balance: Double? = null,
    val balanceBase: Double? = null,
    val totalBalance: Double? = null,
    val totalBalanceBase: Double? = null,
    val baseCurrencyCode: String? = null,
    val asOfDate: String? = null,
    val clearedOnly: Boolean? = null,
    val ticker: String? = null,
    val accountNumber: String? = null,
    val notes: String? = null,
    val interestRate: Double? = null,
    val shares: Long? = null,
    val dataQuality: String? = null,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class SplitModel(
    val categoryId: String,
    val amount: Long,
    val memo: String? = null,
    val tags: List<String>? = null,
    val categoryName: String? = null,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class TransactionModel(
    @JsonSerialize(using = LocalDateSerializer::class)
    @JsonDeserialize(using = LocalDateDeserializer::class)
    val date: LocalDate,
    @JsonSerialize(using = LocalDateSerializer::class)
    @JsonDeserialize(using = LocalDateDeserializer::class)
    val taxDate: LocalDate? = null,
    val description: String,
    val accountId: String,
    val amount: Long,
    val status: TransactionStatus? = null,
    val memo: String? = null,
    val checkNumber: String? = null,
    val tags: List<String>? = null,
    val attachments: List<String>? = null,
    val categoryId: String? = null,
    val splits: List<SplitModel>? = null,
    val shares: Long? = null,
    val price: Double? = null,
    val investAction: InvestTxnType? = null,
    @JsonProperty("is_unconfirmed")
    val isUnconfirmed: Boolean? = null,
    val downloaded: Boolean? = null,
    val fiTxnId: String? = null,
    val id: String? = null,
    val accountName: String? = null,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class SecurityPriceModel(
    @JsonSerialize(using = LocalDateSerializer::class)
    @JsonDeserialize(using = LocalDateDeserializer::class)
    val date: LocalDate,
    val price: Double? = null,
    val close: Double? = null,
    val high: Double? = null,
    val low: Double? = null,
    val volume: Long? = null,
) {
    val effectivePrice: Double
        get() = price ?: close ?: throw IllegalArgumentException("Price entry on date '$date' is missing 'price'")
}

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class UpdateSecurityPricesResult(
    val ticker: String,
    val securityId: String,
    val securityName: String,
    val updatedCount: Int,
    @JsonSerialize(using = LocalDateSerializer::class)
    @JsonDeserialize(using = LocalDateDeserializer::class)
    val firstDate: LocalDate? = null,
    @JsonSerialize(using = LocalDateSerializer::class)
    @JsonDeserialize(using = LocalDateDeserializer::class)
    val lastDate: LocalDate? = null,
    val currentPrice: Double? = null,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class PingModel(
    val status: String,
    val moneydanceVersion: String?,
    val moneydanceBuild: String,
    val dataFile: String,
    val baseCurrency: String?,
    val serverVersion: String,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class NetWorthModel(
    val date: String,
    val netWorth: Double,
    val netWorthFormatted: String,
    val currency: String,
    val balanceType: String,
    val ignoreNetWorthFlags: Boolean,
    val excludeChildrenOfExcludedParents: Boolean,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class CurrencyModel(
    val id: String,
    val code: String,
    val name: String,
    val decimalPlaces: Int,
    val rateToBase: Double,
    @JsonProperty("is_base")
    val isBase: Boolean,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class CurrenciesResponseModel(
    val baseCurrency: String,
    val asOfDate: String,
    val currencies: List<CurrencyModel>,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class InvestmentModel(
    val accountId: String,
    val parentAccountId: String?,
    val accountName: String,
    val securityId: String,
    val ticker: String?,
    val securityName: String,
    val shares: Double,
    val sharesFormatted: String,
    val currentPrice: Double,
    val totalValueBase: Double,
    val currency: String,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class InvestmentsResponseModel(
    val asOfDate: String,
    val baseCurrency: String,
    val totalValueBase: Double,
    val investments: List<InvestmentModel>,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class SecurityPricePointModel(
    val date: String,
    val price: Double,
    val high: Double? = null,
    val low: Double? = null,
    val volume: Long? = null,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class SecurityPricesResponseModel(
    val securityId: String,
    val ticker: String?,
    val name: String,
    val baseCurrency: String,
    val prices: List<SecurityPricePointModel>,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class SecurityTransactionModel(
    val date: String,
    val accountId: String,
    val accountName: String,
    val description: String,
    val shares: Double,
    val sharesFormatted: String,
    val price: Double,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class SecurityPerformanceModel(
    val securityId: String,
    val ticker: String?,
    val name: String,
    val baseCurrency: String,
    val totalShares: Double,
    val totalSharesFormatted: String,
    val currentPrice: Double,
    val currentValueBase: Double,
    val costBasisBase: Double,
    val unrealizedGainBase: Double,
    val roiPercent: Double?,
    val transactions: List<SecurityTransactionModel>,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class AccountHierarchyNode(
    val id: String,
    val name: String,
    val type: String,
    val children: List<AccountHierarchyNode>? = null,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class SecurityMasterEntry(
    val id: String,
    val ticker: String?,
    val name: String,
    val price: Double,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class TagSummaryModel(
    val tag: String,
    val transactionCount: Int,
    val firstDate: String? = null,
    val lastDate: String? = null,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class TagsResponseModel(
    val totalTags: Int,
    val tags: List<TagSummaryModel>,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class SpendingTrendsSummaryModel(
    val totalIncome: Double,
    val totalExpense: Double,
    val netCashFlow: Double,
    val savingsRatePercent: Double? = null,
    val avgMonthlyIncome: Double,
    val avgMonthlyExpense: Double,
    val avgMonthlyNet: Double,
    val transactionCount: Int,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class SpendingPeriodModel(
    val period: String,
    val income: Double,
    val expense: Double,
    val netCashFlow: Double,
    val transactionCount: Int,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class SpendingYearSummaryModel(
    val year: Int,
    val income: Double,
    val expense: Double,
    val netCashFlow: Double,
    val expenseYoyChangePercent: Double? = null,
    val incomeYoyChangePercent: Double? = null,
    val transactionCount: Int,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class SpendingCategoryTrendModel(
    val categoryId: String,
    val categoryName: String,
    val topLevelCategory: String,
    val type: String,
    val total: Double,
    val monthlyAverage: Double,
    val periodAverage: Double,
    val shareOfTypePercent: Double? = null,
    val transactionCount: Int,
    val minPeriod: Double,
    val maxPeriod: Double,
    val yoyChangePercent: Double? = null,
    val byPeriod: Map<String, Double>,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class SpendingTrendsResponseModel(
    val startDate: String,
    val endDate: String,
    val granularity: String,
    val baseCurrency: String,
    val periodCount: Int,
    val monthsCovered: Double,
    val summary: SpendingTrendsSummaryModel,
    val periods: List<SpendingPeriodModel>,
    val yearlySummary: List<SpendingYearSummaryModel>? = null,
    val categories: List<SpendingCategoryTrendModel>,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class ReminderSplitModel(
    val categoryId: String,
    val categoryName: String,
    val categoryType: String,
    val amountBase: Double,
    val memo: String? = null,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class ReminderModel(
    val id: String,
    val description: String,
    val reminderType: String,
    val memo: String? = null,
    val schedule: String,
    val initialDate: String,
    val lastDate: String? = null,
    val lastAcknowledgedDate: String? = null,
    val nextDueDate: String? = null,
    val autoCommitDays: Int,
    val isLoanReminder: Boolean,
    val accountId: String? = null,
    val accountName: String? = null,
    val currencyCode: String? = null,
    val amountNative: Double? = null,
    val amountBase: Double? = null,
    val flowType: String? = null,
    val splits: List<ReminderSplitModel>? = null,
    val occurrencesInWindow: Int,
    val upcomingDates: List<String>,
    val projectedTotalBase: Double? = null,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class ReminderCategoryForecastModel(
    val categoryId: String,
    val categoryName: String,
    val type: String,
    val projectedTotalBase: Double,
    val occurrencesInWindow: Int,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class RemindersSummaryModel(
    val totalReminders: Int,
    val transactionReminders: Int,
    val noteReminders: Int,
    val projectedIncomeTotal: Double,
    val projectedExpenseTotal: Double,
    val projectedTransferTotal: Double,
    val projectedNetCashFlow: Double,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class RemindersResponseModel(
    val startDate: String,
    val endDate: String,
    val baseCurrency: String,
    val summary: RemindersSummaryModel,
    val byCategory: List<ReminderCategoryForecastModel>,
    val reminders: List<ReminderModel>,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class NetWorthHistorySummaryModel(
    val pointCount: Int,
    val startNetWorth: Double,
    val endNetWorth: Double,
    val absoluteChange: Double,
    val percentChange: Double? = null,
    val minNetWorth: Double,
    val minDate: String,
    val maxNetWorth: Double,
    val maxDate: String,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class NetWorthHistoryPointModel(
    val date: String,
    val netWorth: Double,
    val assetsTotal: Double,
    val liabilitiesTotal: Double,
    val byType: Map<String, Double>,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class AccountBalanceSeriesModel(
    val accountId: String,
    val accountName: String,
    val type: String,
    val balances: Map<String, Double>,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class NetWorthHistoryResponseModel(
    val startDate: String,
    val endDate: String,
    val interval: String,
    val baseCurrency: String,
    val summary: NetWorthHistorySummaryModel,
    val points: List<NetWorthHistoryPointModel>,
    val accounts: List<AccountBalanceSeriesModel>? = null,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class InvestmentIncomeSummaryModel(
    val dividendsCash: Double,
    val dividendsReinvested: Double,
    val totalDividends: Double,
    val miscIncome: Double,
    val investmentExpenses: Double,
    val netInvestmentIncome: Double,
    val realizedShortTermGain: Double,
    val realizedLongTermGain: Double,
    val realizedTotalGain: Double,
    val totalProceeds: Double,
    val totalCostBasis: Double,
    val totalTaxableInvestmentReturn: Double,
    val incomeEventCount: Int,
    val saleEventCount: Int,
    val warnings: List<String>? = null,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class InvestmentIncomePeriodModel(
    val period: String,
    val dividendsCash: Double,
    val dividendsReinvested: Double,
    val miscIncome: Double,
    val investmentExpenses: Double,
    val netInvestmentIncome: Double,
    val realizedShortTermGain: Double,
    val realizedLongTermGain: Double,
    val realizedTotalGain: Double,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class InvestmentIncomeAccountModel(
    val accountId: String,
    val accountName: String,
    val dividendsCash: Double,
    val dividendsReinvested: Double,
    val miscIncome: Double,
    val investmentExpenses: Double,
    val netInvestmentIncome: Double,
    val realizedShortTermGain: Double,
    val realizedLongTermGain: Double,
    val realizedTotalGain: Double,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class InvestmentIncomeSecurityModel(
    val securityId: String,
    val ticker: String? = null,
    val securityName: String,
    val dividendsCash: Double,
    val dividendsReinvested: Double,
    val miscIncome: Double,
    val realizedShortTermGain: Double,
    val realizedLongTermGain: Double,
    val realizedTotalGain: Double,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class InvestmentIncomeEventModel(
    val date: String,
    val accountId: String,
    val accountName: String,
    val eventType: String,
    val securityId: String? = null,
    val ticker: String? = null,
    val securityName: String? = null,
    val description: String,
    val amountBase: Double? = null,
    val proceedsBase: Double? = null,
    val costBasisBase: Double? = null,
    val shortTermGainBase: Double? = null,
    val longTermGainBase: Double? = null,
    val realizedGainBase: Double? = null,
    val warning: String? = null,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class InvestmentIncomeResponseModel(
    val startDate: String,
    val endDate: String,
    val granularity: String,
    val baseCurrency: String,
    val summary: InvestmentIncomeSummaryModel,
    val periods: List<InvestmentIncomePeriodModel>,
    val byAccount: List<InvestmentIncomeAccountModel>,
    val bySecurity: List<InvestmentIncomeSecurityModel>,
    val events: List<InvestmentIncomeEventModel>? = null,
)

data class AccountFilter(
    val types: Set<AccountKind>? = null,
    val name: String? = null,
    val id: String? = null,
    val limit: Int? = null,
    val asOfDateInt: Int? = null,
    val clearedOnly: Boolean = false,
    val includeInactive: Boolean = true,
    val includeHidden: Boolean = true,
    val includeBalances: Boolean = true,
)

interface AccountRepository {
    fun ping(serverVersion: String): PingModel

    fun listAccounts(filter: AccountFilter = AccountFilter()): List<AccountModel>

    fun listCategories(filter: AccountFilter = AccountFilter()): List<AccountModel>

    fun getTransactions(
        accountId: String? = null,
        afterDate: LocalDate,
        beforeDate: LocalDate? = null,
        description: String? = null,
        isUnconfirmed: Boolean? = null,
        categoryId: String? = null,
        includeSubaccounts: Boolean = false,
        includeTags: Set<String>? = null,
        excludeTags: Set<String>? = null,
        limit: Int? = null,
    ): List<TransactionModel>

    fun createTransactions(transactions: List<TransactionModel>)

    fun updateSecurityPrices(
        tickerOrId: String,
        prices: List<SecurityPriceModel>,
    ): UpdateSecurityPricesResult

    fun getNetWorth(
        asOfDateInt: Int? = null,
        balanceType: String = "current",
        ignoreNetWorthFlags: Boolean = false,
        excludeChildrenOfExcludedParents: Boolean = true,
    ): NetWorthModel

    fun getCurrencies(asOfDateInt: Int? = null): CurrenciesResponseModel

    fun getInvestments(
        asOfDateInt: Int? = null,
        accountId: String? = null,
        includeZeroBalance: Boolean = false,
    ): InvestmentsResponseModel

    fun getSecurityPrices(
        ticker: String? = null,
        securityId: String? = null,
        startDateInt: Int,
        endDateInt: Int,
    ): SecurityPricesResponseModel

    fun getSecurityPerformance(
        ticker: String? = null,
        securityId: String? = null,
        accountId: String? = null,
    ): SecurityPerformanceModel

    fun listTags(
        minDateInt: Int? = null,
        maxDateInt: Int? = null,
    ): TagsResponseModel

    fun getSpendingTrends(
        startDateInt: Int,
        endDateInt: Int,
        granularity: String = "month",
        type: String = "all",
        categoryIds: Set<String>? = null,
        accountIds: Set<String>? = null,
        includeTags: Set<String>? = null,
        excludeTags: Set<String>? = null,
        rollupDepth: Int? = null,
        includeUnconfirmed: Boolean = true,
        useTaxDate: Boolean = false,
        topNCategories: Int? = null,
    ): SpendingTrendsResponseModel

    fun getReminders(
        startDateInt: Int,
        endDateInt: Int,
        includeNotes: Boolean = false,
        includeExpired: Boolean = false,
        accountId: String? = null,
    ): RemindersResponseModel

    fun getNetWorthHistory(
        startDateInt: Int,
        endDateInt: Int,
        interval: String = "month",
        accountIds: Set<String>? = null,
        includeAccounts: Boolean = false,
        clearedOnly: Boolean = false,
        ignoreNetWorthFlags: Boolean = false,
        excludeChildrenOfExcludedParents: Boolean = true,
    ): NetWorthHistoryResponseModel

    fun getInvestmentIncome(
        startDateInt: Int,
        endDateInt: Int,
        granularity: String = "year",
        accountIds: Set<String>? = null,
        includeRealizedGains: Boolean = true,
        includeTransactions: Boolean = false,
    ): InvestmentIncomeResponseModel

    fun getAccountHierarchy(): AccountHierarchyNode?

    fun getCategoryHierarchy(): List<AccountHierarchyNode>

    fun getSecurityMaster(): List<SecurityMasterEntry>
}

class LocalDateSerializer : JsonSerializer<LocalDate>() {
    override fun serialize(
        value: LocalDate,
        gen: JsonGenerator,
        serializers: SerializerProvider,
    ) {
        gen.writeString(value.toString())
    }
}

class LocalDateDeserializer : JsonDeserializer<LocalDate>() {
    override fun deserialize(
        p: JsonParser,
        ctxt: DeserializationContext,
    ): LocalDate = LocalDate.parse(p.text)
}

internal fun todayDateInt(): Int = LocalDate.now().toMoneydanceDateInt()

internal fun LocalDate.toMoneydanceDateInt(): Int = year * 10000 + monthValue * 100 + dayOfMonth

internal fun String.toMoneydanceDateInt(): Int = replace("-", "").toInt()

internal fun Int.toLocalDate(): LocalDate =
    if (this <= 0) LocalDate.EPOCH else LocalDate.of(this / 10000, (this / 100) % 100, this % 100)

internal fun Int.toIsoDateString(): String {
    val s = toString()
    if (s.length != 8) return s
    return "${s.substring(0, 4)}-${s.substring(4, 6)}-${s.substring(6, 8)}"
}
