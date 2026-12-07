package com.billing.pos.dto;

import lombok.Data;

@Data
public class BillingOptionsData {
    private Integer discPer;
    private Boolean canBillWithoutStock;
    private Boolean loyaltyEnabled;
    private Double loyaltyPercent;
}
