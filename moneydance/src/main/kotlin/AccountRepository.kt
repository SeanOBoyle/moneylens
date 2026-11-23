package com.moneydance.modules.features.moneylens

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.databind.PropertyNamingStrategies
import com.fasterxml.jackson.databind.annotation.JsonNaming
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class AccountModel(
    val id: String,
    val name: String,
    val fullName: String,
    val type: String,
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
    val memo: String?,
    val tags: List<String>?,
    val categoryName: String? = null,
)

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy::class)
@JsonInclude(JsonInclude.Include.NON_NULL)
data class TransactionModel(
    val date: String,
    val taxDate: String?,
    val description: String,
    val accountId: String,
    val amount: Long,
    val status: String?,
    val memo: String?,
    val checkNumber: String?,
    val tags: List<String>?,
    val attachments: List<String>?,
    val categoryId: String?,
    val splits: List<SplitModel>?,
    val shares: Long? = null,
    val price: Double? = null,
    val investAction: String? = null,
    @JsonProperty("is_unconfirmed")
    val isUnconfirmed: Boolean? = null,
    val downloaded: Boolean? = null,
    val fiTxnId: String? = null,
    val id: String? = null,
    val accountName: String? = null,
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

data class AccountFilter(
    val types: Set<String>? = null,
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
        afterDateInt: Int,
        beforeDateInt: Int? = null,
        description: String? = null,
        isUnconfirmed: Boolean? = null,
        categoryId: String? = null,
        includeSubaccounts: Boolean = false,
        limit: Int? = null,
    ): List<TransactionModel>

    fun createTransactions(transactions: List<TransactionModel>)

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

    fun getAccountHierarchy(): AccountHierarchyNode?

    fun getCategoryHierarchy(): List<AccountHierarchyNode>

    fun getSecurityMaster(): List<SecurityMasterEntry>
}

internal fun todayDateInt(): Int =
    LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE).toInt()

internal fun String.toMoneydanceDateInt(): Int = replace("-", "").toInt()

internal fun Int.toIsoDateString(): String {
    val s = toString()
    if (s.length != 8) return s
    return "${s.substring(0, 4)}-${s.substring(4, 6)}-${s.substring(6, 8)}"
}
