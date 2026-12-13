USE CinemaBookingDB;
GO

-- Migration: bổ sung cột xác thực người dùng nếu bạn đã chạy cinema_booking_db.sql trước đó
IF COL_LENGTH('dbo.Users', 'PasswordHash') IS NULL
BEGIN
    ALTER TABLE dbo.Users ADD PasswordHash VARCHAR(255) NULL;
END
GO

IF COL_LENGTH('dbo.Users', 'Role') IS NULL
BEGIN
    ALTER TABLE dbo.Users ADD Role VARCHAR(20) NOT NULL CONSTRAINT DF_Users_Role DEFAULT 'CUSTOMER';
    ALTER TABLE dbo.Users ADD CONSTRAINT CK_Users_Role CHECK (Role IN ('CUSTOMER', 'ADMIN'));
END
GO
