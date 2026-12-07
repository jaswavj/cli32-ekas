package com.billing.master.dto;

import lombok.Data;

@Data
public class BulkUpdateItem {
    private Long productId;
    private Long batchId;
    private String code;
    private String tamilName;
    private Double cost;
    private Double mrp;
    private Double wholesaleRate;
    private Double actualMrp;
    private Integer gst;
}
