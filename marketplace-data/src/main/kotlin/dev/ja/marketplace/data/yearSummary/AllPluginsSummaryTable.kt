/*
 * Copyright (c) 2026 Joachim Ansorg.
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package dev.ja.marketplace.data.yearSummary

import dev.ja.marketplace.churn.COMBINED_CHURN_TOOLTIP
import dev.ja.marketplace.churn.ChurnResult
import dev.ja.marketplace.churn.ChurnValidities
import dev.ja.marketplace.churn.isCountedByChurn
import dev.ja.marketplace.churn.licenseChurnProcessor
import dev.ja.marketplace.client.LicenseInfo
import dev.ja.marketplace.client.YearMonthDay
import dev.ja.marketplace.client.YearMonthDayRange
import dev.ja.marketplace.client.model.DailyDownload
import dev.ja.marketplace.client.model.MonthlyDownload
import dev.ja.marketplace.client.model.PluginSale
import dev.ja.marketplace.data.*
import dev.ja.marketplace.data.chart.ChartMetric
import dev.ja.marketplace.data.trackers.AnnualRecurringRevenueTracker
import dev.ja.marketplace.data.trackers.MonetaryAmountTracker
import dev.ja.marketplace.data.trackers.MonthlyRecurringRevenueTracker
import dev.ja.marketplace.data.trackers.PaymentAmountTracker
import dev.ja.marketplace.data.trackers.RecurringRevenueSales
import dev.ja.marketplace.exchangeRate.ExchangeRates
import java.math.BigInteger

/**
 * The sales, recurring revenue and downloads of all paid plugins of the account by year or by month, like the columns
 * of [YearlySummaryTable]. The data of the plugins is added with [add], it doesn't use the data of a single plugin.
 *
 * MRR and ARR are the sums of the MRR and ARR of the plugins at the end of each period, with the rules of the overview.
 * The churn rate is the combined churn of the paid licenses of all plugins, the licenses of each plugin are counted
 * like in the table of the years of the plugin. The churn of a month is a monthly rate, of a year an annual rate.
 *
 * @param period [ChartPeriod.Year] for the table of the years, [ChartPeriod.Month] for the table of the months.
 */
class AllPluginsSummaryTable(
    private val displayExchangeRates: ExchangeRates,
    private val period: ChartPeriod = ChartPeriod.Year,
    private val today: YearMonthDay = YearMonthDay.now(),
) : SimpleDataTable(
    if (period == ChartPeriod.Month) "Months" else "Years",
    if (period == ChartPeriod.Month) "all-plugins-months" else "all-plugins",
    "table-column-wide table-fixed-columns",
) {
    init {
        require(period != ChartPeriod.Day) { "The table of all plugins has no rows of days" }
    }

    private val periodName = if (period == ChartPeriod.Month) "month" else "year"

    private val columnPeriod = DataTableColumn(periodName, null)
    private val columnSalesTotal = DataTableColumn("sales", "Sales Total", "num", chartMeasure = ChartMeasure.Flow, chartMetric = ChartMetric.Sales.id)
    private val columnSalesFees = DataTableColumn("fees", "Fees", "num", chartMeasure = ChartMeasure.Flow, chartMetric = ChartMetric.Fees.id)
    private val columnSalesPaid = DataTableColumn("paid", "Invoice", "num", chartMeasure = ChartMeasure.Flow, chartMetric = ChartMetric.Invoice.id)
    private val columnMrr = DataTableColumn(
        "mrr", "MRR", "num", tooltip = "Monthly recurring revenue at the end of the $periodName",
        chartMeasure = ChartMeasure.Stock, chartMetric = ChartMetric.Mrr.id,
    )
    private val columnArr = DataTableColumn(
        "arr", "ARR", "num", tooltip = "Annual recurring revenue at the end of the $periodName",
        chartMeasure = ChartMeasure.Stock, chartMetric = ChartMetric.Arr.id,
    )
    private val columnChurn = DataTableColumn(
        "churn-combined-paid", "Churn (all)", "num num-percentage", tooltip = COMBINED_CHURN_TOOLTIP,
        chartMeasure = ChartMeasure.Ratio, chartMetric = ChartMetric.ChurnCombined.id,
    )
    private val columnDownloads = DataTableColumn(
        "downloads", "↓", "num col-symbol", chartTitle = "Downloads", tooltip = "Downloads",
        chartMeasure = ChartMeasure.Flow, chartMetric = ChartMetric.Downloads.id,
    )

    // the keys are the first days of the periods
    private val totalSales = PaymentAmountTracker(YearMonthDayRange.MAX, displayExchangeRates)
    private val salesByPeriod = HashMap<YearMonthDay, PaymentAmountTracker>()
    private val downloadsByPeriod = HashMap<YearMonthDay, BigInteger>()
    private val mrrByPeriod = HashMap<YearMonthDay, MonetaryAmountTracker>()
    private val arrByPeriod = HashMap<YearMonthDay, MonetaryAmountTracker>()
    private val churnByPeriod = HashMap<YearMonthDay, ChurnResult<LicenseInfo>>()
    private val currentPeriod = periodStart(today)

    override val isChartable: Boolean = true
    override val chartPeriod: ChartPeriod = period

    // the last three years or months, the earlier periods are shown on demand
    override val collapsedRowCount: Int = 3

    override val columns: List<DataTableColumn> = listOf(
        columnPeriod, columnSalesTotal, columnSalesFees, columnSalesPaid, columnMrr, columnArr, columnChurn, columnDownloads,
    )

    /** The first day with data of the plugins, the sums of the first period only cover a part of it. */
    private var start: YearMonthDay? = null

    /**
     * Adds the sales, the licenses and the downloads of a plugin.
     *
     * @param dailyDownloads The downloads of each day, for the first day with data.
     */
    fun add(sales: List<PluginSale>, licenses: List<LicenseInfo>, downloads: List<MonthlyDownload>, dailyDownloads: List<DailyDownload> = emptyList()) {
        // the first day like the charts, see ChartMetricValues
        start = listOfNotNull(
            start,
            sales.minOfOrNull { it.date },
            licenses.mapNotNull { it.validity?.start }.minOrNull(),
            dailyDownloads.filter { it.downloads > 0 }.minOfOrNull { it.day },
        ).minOrNull()
        for (sale in sales) {
            totalSales.add(sale.date, sale.amountUSD, sale.amount)
            val periodStart = periodStart(sale.date)
            salesByPeriod.getOrPut(periodStart) { PaymentAmountTracker(periodRange(periodStart), displayExchangeRates) }
                .add(sale.date, sale.amountUSD, sale.amount)
        }
        for (download in downloads) {
            downloadsByPeriod.merge(periodStart(download.firstOfMonth), download.downloads.toBigInteger(), BigInteger::add)
        }

        // the trackers of each plugin, the IDs of the licenses of different plugins could be the same
        val firstDay = licenses.mapNotNull { it.validity?.start }.minOrNull() ?: return
        val subscriptions = licenses.filter(RecurringRevenueSales::isRecurring)
        val churnValidities = ChurnValidities(licenses)
        var periodStart = periodStart(firstDay)
        while (periodStart <= currentPeriod) {
            // the recurring revenue of the current period at today
            val range = periodRange(periodStart).let { it.copy(end = minOf(it.end, today)) }
            val mrr = MonthlyRecurringRevenueTracker(range, displayExchangeRates)
            val arr = AnnualRecurringRevenueTracker(range, displayExchangeRates)
            for (license in subscriptions) {
                mrr.processLicenseSale(license)
                arr.processLicenseSale(license)
            }
            mrrByPeriod.getOrPut(periodStart) { MonetaryAmountTracker(displayExchangeRates) }.add(mrr.getResult().amounts)
            arrByPeriod.getOrPut(periodStart) { MonetaryAmountTracker(displayExchangeRates) }.add(arr.getResult().amounts)

            // the churn of the current period until today, licenses expiring later in the period may still be renewed
            val churn = licenseChurnProcessor(range)
            for (license in licenses) {
                val validity = churnValidities.validity(license) ?: continue
                churn.processValue(license, validity, license.isCountedByChurn(null))
            }
            churnByPeriod.merge(periodStart, churn.getResult(null), ChurnResult<LicenseInfo>::plus)

            periodStart = nextPeriod(periodStart)
        }
    }

    override suspend fun init(data: PluginData) {
        throw UnsupportedOperationException("The data of all plugins is added with add()")
    }

    override suspend fun process(licenseInfo: LicenseInfo) {
    }

    override suspend fun createSections(): List<DataTableSection> {
        val firstPeriod = (salesByPeriod.keys + downloadsByPeriod.keys + mrrByPeriod.keys).minOrNull() ?: return emptyList()

        // the periods without data between the first period and today are shown, too
        val periods = generateSequence(currentPeriod) { previousPeriod(it).takeIf { previous -> previous >= firstPeriod } }
        val rows = periods.map { periodStart ->
            val sales = salesByPeriod[periodStart] ?: PaymentAmountTracker(periodRange(periodStart), displayExchangeRates)
            val isCurrent = periodStart == currentPeriod
            // the sums of the current period and of the first period, if the plugins started within the period
            val isPartial = isPartialPeriod(periodStart, start)
            val incompleteSums = isCurrent || isPartial
            SimpleDateTableRow(
                values = mapOf(
                    columnPeriod to periodLabel(periodStart),
                    columnSalesTotal to incompleteIf(sales.totalAmount, incompleteSums),
                    columnSalesFees to incompleteIf(sales.feesAmount, incompleteSums),
                    columnSalesPaid to incompleteIf(sales.paidAmount, incompleteSums),
                    // the recurring revenue of the current period is incomplete,
                    // it's the value of today, it changes until the end of the period
                    columnMrr to recurringRevenue(mrrByPeriod[periodStart], isCurrent),
                    columnArr to recurringRevenue(arrByPeriod[periodStart], isCurrent),
                    columnChurn to (churnByPeriod[periodStart]?.getRenderedChurnRate(null, isIncomplete = incompleteSums) ?: NoValue),
                    // the downloads of a day are reported on the next day at the earliest
                    columnDownloads to incompleteIf(downloadsByPeriod[periodStart] ?: BigInteger.ZERO, incompleteSums),
                ),
                tooltips = mapOf(
                    columnMrr to IncompleteRecurringRevenueTooltip.takeIf { isCurrent },
                    columnArr to IncompleteRecurringRevenueTooltip.takeIf { isCurrent },
                    columnChurn to churnByPeriod[periodStart]?.takeIf { it.previousActiveItemCount > 0 }?.getChurnRateTooltip(isIncomplete = isCurrent),
                    columnDownloads to IncompleteDownloadsTooltip.takeIf { isCurrent },
                    columnPeriod to start?.let(::partialPeriodTooltip).takeIf { isPartial },
                ),
                cssClass = if (isCurrent) "today" else null,
            )
        }.toList()

        return listOf(
            SimpleTableSection(
                rows = rows,
                footer = SimpleTableSection(
                    SimpleDateTableRow(
                        values = mapOf(
                            columnSalesTotal to totalSales.totalAmount,
                            columnSalesFees to totalSales.feesAmount,
                            columnSalesPaid to totalSales.paidAmount,
                            columnDownloads to downloadsByPeriod.values.fold(BigInteger.ZERO, BigInteger::add),
                        ),
                    )
                )
            )
        )
    }

    private fun recurringRevenue(amounts: MonetaryAmountTracker?, isIncomplete: Boolean): Any {
        val amount = (amounts ?: MonetaryAmountTracker(displayExchangeRates)).getTotalAmount()
        return if (isIncomplete) IncompleteValue(amount) else amount
    }

    /** @return The first day of the year or month of the [date]. */
    private fun periodStart(date: YearMonthDay): YearMonthDay = when (period) {
        ChartPeriod.Month -> YearMonthDay(date.year, date.month, 1)
        else -> YearMonthDay(date.year, 1, 1)
    }

    private fun periodRange(periodStart: YearMonthDay): YearMonthDayRange = when (period) {
        ChartPeriod.Month -> YearMonthDayRange.ofMonth(periodStart.year, periodStart.month)
        else -> YearMonthDayRange.ofYear(periodStart.year)
    }

    private fun nextPeriod(periodStart: YearMonthDay): YearMonthDay = when (period) {
        ChartPeriod.Month -> periodStart.add(0, 1, 0)
        else -> periodStart.add(1, 0, 0)
    }

    private fun previousPeriod(periodStart: YearMonthDay): YearMonthDay = when (period) {
        ChartPeriod.Month -> periodStart.add(0, -1, 0)
        else -> periodStart.add(-1, 0, 0)
    }

    /** The first column: the year as number or the month as `2024-05`, see [ChartValues.xValue]. */
    private fun periodLabel(periodStart: YearMonthDay): Any = when (period) {
        ChartPeriod.Month -> monthLabel(periodStart.year, periodStart.month)
        else -> periodStart.year
    }
}
