package com.lingmao.scm.module.board.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 一条已审核采购单的明细，数量按采购单位。
 * @param purchaseOrderId 采购单 id
 * @param purchaseNo 采购单号
 * @param orderDate 下单日期
 * @param companyName 下单主体
 * @param supplierId 供应商 id
 * @param supplierName 供应商简称
 * @param materialCode 物料编码
 * @param materialName 物料名称
 * @param colorName 物料 SKU 的颜色
 * @param spec 物料 SKU 的规格
 * @param unit 采购单位字典值
 * @param qty 订单数
 * @param inQty 已入库数减退货数
 * @param offsetIn 其他行冲入本行的数量
 * @param offsetOut 本行冲给其他行的数量
 * @param pendingQty 未入库数，最低为零
 * @param deliveryDate 行交期，未单列时取单头交期
 * @param expectedDate 预计到货日
 * @param state NONE 未到货，PARTIAL 部分到货，DONE 已到齐，ENDED 没到齐但采购单已完成或结案（不会再送，不算待送货合计）
 * @param buyerName 采购员姓名
 */
public record PurchaseArrivalRow(Long purchaseOrderId, String purchaseNo, LocalDate orderDate, String companyName,
                                 Long supplierId, String supplierName, String materialCode, String materialName,
                                 String colorName, String spec, String unit, BigDecimal qty, BigDecimal inQty,
                                 BigDecimal offsetIn, BigDecimal offsetOut, BigDecimal pendingQty, LocalDate deliveryDate,
                                 LocalDate expectedDate, String state, String buyerName) {}
