USE CinemaBookingDB;
GO

-- Migration cho các bản sửa lỗi mức Cao 
-- 1. Lưu SeatIds & HeldByClientId vào Bookings để khôi phục khi Server restart
IF COL_LENGTH('dbo.Bookings', 'SeatIds') IS NULL
BEGIN
    ALTER TABLE dbo.Bookings ADD SeatIds VARCHAR(500) NULL;
END
GO

IF COL_LENGTH('dbo.Bookings', 'HeldByClientId') IS NULL
BEGIN
    ALTER TABLE dbo.Bookings ADD HeldByClientId VARCHAR(100) NULL;
END
GO

-- 2. Mở rộng CHECK constraint Status để hỗ trợ trạng thái PAID_EXPIRED (thanh toán sau khi hết hạn giữ ghế)
DECLARE @ConstraintName NVARCHAR(128);
SELECT @ConstraintName = cc.name
FROM sys.check_constraints cc
JOIN sys.columns c ON cc.parent_object_id = c.object_id AND cc.parent_column_id = c.column_id
WHERE cc.parent_object_id = OBJECT_ID('dbo.Bookings') AND c.name = 'Status';

IF @ConstraintName IS NOT NULL
BEGIN
    EXEC('ALTER TABLE dbo.Bookings DROP CONSTRAINT ' + @ConstraintName);
END
GO

ALTER TABLE dbo.Bookings
    ADD CONSTRAINT CK_Bookings_Status
    CHECK (Status IN ('PENDING_PAYMENT', 'PAID', 'PAID_EXPIRED', 'CANCELLED', 'EXPIRED', 'FAILED'));
GO
