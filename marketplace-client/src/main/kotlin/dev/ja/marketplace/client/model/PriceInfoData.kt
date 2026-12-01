/*
 * Copyright (c) 2024-2026 Joachim Ansorg.
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package dev.ja.marketplace.client.model

import dev.ja.marketplace.client.BigDecimalSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.math.BigDecimal

/**
 * The price of a license. The Marketplace adds the discounted prices only while the plugin has a discount, e.g. a sale
 * of the vendor, and only to the price of the first year.
 */
@Serializable
data class PriceInfoData(
    @SerialName("price")
    @Serializable(BigDecimalSerializer::class)
    val price: BigDecimal,
    @SerialName("priceTaxed")
    @Serializable(BigDecimalSerializer::class)
    val priceTaxed: BigDecimal? = null,
    @SerialName("newShopCode")
    val newShopCode: String,
    /** The price with the current discount, `null` if the plugin has no discount. */
    @SerialName("priceDiscounted")
    @Serializable(BigDecimalSerializer::class)
    val priceDiscounted: BigDecimal? = null,
    /** The price with the current discount and the taxes of the country, `null` if the plugin has no discount. */
    @SerialName("priceDiscountedTaxed")
    @Serializable(BigDecimalSerializer::class)
    val priceDiscountedTaxed: BigDecimal? = null,
)