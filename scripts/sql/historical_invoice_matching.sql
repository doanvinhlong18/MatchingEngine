-- Read-only extraction. @CompanyId is the SQL Server UUID order, not the API UUID.
-- A missing link remains a missing link; it is never a NONE label.
SELECT
    h.ID AS voucher_id_db, d.ID AS voucher_line_id_db,
    h.CompanyID AS company_id_db, h.Recorded AS recorded,
    h.NoFBook AS voucher_number, h.InvoiceNo AS voucher_invoice_number,
    h.Date AS voucher_date, h.InvoiceDate AS voucher_invoice_date,
    h.created_date AS voucher_created_at, h.modified_date AS voucher_modified_at,
    d.OrderPriority AS voucher_line_order, d.Description AS voucher_description,
    d.MaterialGoodsID AS target_material_id_db, d.UnitID AS voucher_unit_id_db,
    vu.UnitName AS voucher_unit, d.Quantity AS voucher_quantity,
    d.UnitPriceOriginal AS voucher_unit_price, d.AmountOriginal AS voucher_amount,
    d.SABillID AS voucher_bill_id_db, d.SABillDetailID AS invoice_line_id_db,
    bh.ID AS invoice_id_db, bd.ID AS resolved_invoice_line_id_db,
    bh.CompanyID AS invoice_company_id_db,
    bh.InvoiceNo AS invoice_number, bh.InvoiceSeries AS invoice_series,
    bh.InvoiceDate AS invoice_date, bh.created_date AS invoice_created_at,
    bd.OrderPriority AS invoice_line_order, bd.Description AS invoice_description,
    bd.MaterialGoodsID AS invoice_material_id_db, bd.UnitID AS invoice_unit_id_db,
    iu.UnitName AS invoice_unit, bd.Quantity AS invoice_quantity,
    bd.UnitPriceOriginal AS invoice_unit_price, bd.AmountOriginal AS invoice_amount,
    m.ID AS resolved_target_id_db, m.CompanyID AS target_company_id_db,
    m.IsActive AS target_active,
    CASE WHEN m.CompanyID = h.CompanyID THEN m.MaterialGoodsCode END AS target_code,
    CASE WHEN m.CompanyID = h.CompanyID THEN m.MaterialGoodsName END AS target_name
FROM dbo.SAInvoice h
JOIN dbo.SAInvoiceDetail d ON d.SAInvoiceID = h.ID
LEFT JOIN dbo.SABillDetail bd ON bd.ID = d.SABillDetailID
    AND EXISTS (SELECT 1 FROM dbo.SABill b WHERE b.ID = bd.SABillID AND b.CompanyID = h.CompanyID)
LEFT JOIN dbo.SABill bh ON bh.ID = bd.SABillID AND bh.CompanyID = h.CompanyID
LEFT JOIN dbo.MaterialGoods m ON m.ID = d.MaterialGoodsID
LEFT JOIN dbo.Unit iu ON iu.ID = bd.UnitID
LEFT JOIN dbo.Unit vu ON vu.ID = d.UnitID
WHERE h.CompanyID = @CompanyId
    AND (h.created_date IS NULL OR h.created_date < @CreatedBefore)
ORDER BY h.Date, h.ID, d.OrderPriority, d.ID;
