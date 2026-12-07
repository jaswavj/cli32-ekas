package com.billing.admin.dto;

import lombok.Data;

@Data
public class LoyaltyCustomerData {
    private Long id;
    private String name;
    private String phone;
    private Double points;
}
