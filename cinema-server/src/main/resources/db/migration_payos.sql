USE CinemaBookingDB;
GO

-- Migration chuyển thanh toán sang payOS (sửa lỗi P6).
-- CHECK constraint cũ chỉ cho phép PaymentMethod IN ('VNPAY', 'MOMO', 'MOCK') nên mọi đơn 'PAYOS' bị từ chối.
-- Thay bằng constraint mới cho phép 'PAYOS'; vẫn giữ 3 giá trị cũ để các đơn lịch sử không vi phạm.
-- Chạy được nhiều lần (idempotent).

DECLARE @tables TABLE (TableName SYSNAME);
INSERT INTO @tables VALUES ('dbo.Bookings'), ('dbo.Payments');

DECLARE @table SYSNAME, @constraint SYSNAME;
DECLARE table_cursor CURSOR LOCAL FAST_FORWARD FOR SELECT TableName FROM @tables;
OPEN table_cursor;
FETCH NEXT FROM table_cursor INTO @table;
WHILE @@FETCH_STATUS = 0
BEGIN
    SET @constraint = NULL;
    SELECT @constraint = cc.name
    FROM sys.check_constraints cc
    JOIN sys.columns c ON cc.parent_object_id = c.object_id AND cc.parent_column_id = c.column_id
    WHERE cc.parent_object_id = OBJECT_ID(@table) AND c.name = 'PaymentMethod';

    IF @constraint IS NOT NULL
        EXEC('ALTER TABLE ' + @table + ' DROP CONSTRAINT ' + @constraint);

    FETCH NEXT FROM table_cursor INTO @table;
END
CLOSE table_cursor;
DEALLOCATE table_cursor;
GO

ALTER TABLE dbo.Bookings
    ADD CONSTRAINT CK_Bookings_PaymentMethod
    CHECK (PaymentMethod IN ('PAYOS', 'VNPAY', 'MOMO', 'MOCK'));
GO

ALTER TABLE dbo.Payments
    ADD CONSTRAINT CK_Payments_PaymentMethod
    CHECK (PaymentMethod IN ('PAYOS', 'VNPAY', 'MOMO', 'MOCK'));
GO

-- Đổi các đơn mẫu (dữ liệu demo) sang PAYOS cho thống nhất
UPDATE dbo.Bookings SET PaymentMethod = 'PAYOS' WHERE BookingId LIKE 'BK-DEMO-%';
UPDATE dbo.Payments SET PaymentMethod = 'PAYOS' WHERE BookingId LIKE 'BK-DEMO-%';
GO
