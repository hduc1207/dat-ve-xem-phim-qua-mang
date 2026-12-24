IF DB_ID('CinemaBookingDB') IS NULL
BEGIN
    CREATE DATABASE CinemaBookingDB;
END;
GO

USE CinemaBookingDB;
GO

-- ============================================================================
-- 1. TẠO 8 BẢNG CỐT LÕI
-- ============================================================================

-- 1.1. Khách hàng (com.cinema.shared.model.User)
IF OBJECT_ID('dbo.Users', 'U') IS NULL
BEGIN
    CREATE TABLE dbo.Users (
        UserId       VARCHAR(50)   NOT NULL PRIMARY KEY,
        FullName     NVARCHAR(100) NOT NULL,
        Email        VARCHAR(150)  NOT NULL UNIQUE,
        Phone        VARCHAR(20)   NOT NULL,
        PasswordHash VARCHAR(255)  NULL,
        Role         VARCHAR(20)   NOT NULL CONSTRAINT DF_Users_Role DEFAULT 'CUSTOMER'
                     CONSTRAINT CK_Users_Role CHECK (Role IN ('CUSTOMER', 'ADMIN')),
        CreatedAt    DATETIME2     NOT NULL DEFAULT SYSUTCDATETIME()
    );
END;
GO

-- 1.2. Phim (com.cinema.shared.model.Movie)
IF OBJECT_ID('dbo.Movies', 'U') IS NULL
BEGIN
    CREATE TABLE dbo.Movies (
        MovieId         VARCHAR(50)   NOT NULL PRIMARY KEY,
        Title           NVARCHAR(200) NOT NULL,
        Genre           NVARCHAR(100) NOT NULL,
        DurationMinutes INT           NOT NULL CHECK (DurationMinutes > 0),
        AgeRating       VARCHAR(20)   NOT NULL,
        PosterUrl       VARCHAR(500)  NULL,
        Description     NVARCHAR(MAX) NULL,
        CreatedAt       DATETIME2     NOT NULL DEFAULT SYSUTCDATETIME()
    );
END;
GO

-- 1.3. Phòng chiếu (com.cinema.shared.model.CinemaRoom)
IF OBJECT_ID('dbo.CinemaRooms', 'U') IS NULL
BEGIN
    CREATE TABLE dbo.CinemaRooms (
        RoomId    VARCHAR(50)   NOT NULL PRIMARY KEY,
        RoomName  NVARCHAR(100) NOT NULL,
        TotalRows INT           NOT NULL CHECK (TotalRows > 0),
        TotalCols INT           NOT NULL CHECK (TotalCols > 0)
    );
END;
GO

-- 1.4. Suất chiếu (com.cinema.shared.model.Showtime)
IF OBJECT_ID('dbo.Showtimes', 'U') IS NULL
BEGIN
    CREATE TABLE dbo.Showtimes (
        ShowtimeId VARCHAR(50)    NOT NULL PRIMARY KEY,
        MovieId    VARCHAR(50)    NOT NULL,
        RoomId     VARCHAR(50)    NOT NULL,
        StartTime  DATETIME2      NOT NULL,
        BasePrice  DECIMAL(18, 2) NOT NULL CHECK (BasePrice >= 0),

        CONSTRAINT FK_Showtimes_Movies FOREIGN KEY (MovieId) REFERENCES dbo.Movies(MovieId),
        CONSTRAINT FK_Showtimes_Rooms  FOREIGN KEY (RoomId)  REFERENCES dbo.CinemaRooms(RoomId)
    );
END;
GO

-- 1.5. Sơ đồ ghế theo từng suất chiếu (com.cinema.shared.model.Seat)
IF OBJECT_ID('dbo.ShowtimeSeats', 'U') IS NULL
BEGIN
    CREATE TABLE dbo.ShowtimeSeats (
        ShowtimeId     VARCHAR(50)    NOT NULL,
        SeatId         VARCHAR(10)    NOT NULL,
        RowLabel       VARCHAR(5)     NOT NULL,
        RowIndex       INT            NOT NULL,
        ColIndex       INT            NOT NULL,
        SeatType       VARCHAR(20)    NOT NULL CHECK (SeatType IN ('STANDARD', 'VIP', 'COUPLE')),
        Price          DECIMAL(18, 2) NOT NULL CHECK (Price >= 0),
        Status         VARCHAR(20)    NOT NULL DEFAULT 'AVAILABLE' CHECK (Status IN ('AVAILABLE', 'HOLDING', 'BOOKED')),
        HeldByClientId VARCHAR(100)   NULL,
        HoldExpiresAt  DATETIME2      NULL,

        CONSTRAINT PK_ShowtimeSeats PRIMARY KEY (ShowtimeId, SeatId),
        CONSTRAINT FK_ShowtimeSeats_Showtimes FOREIGN KEY (ShowtimeId) REFERENCES dbo.Showtimes(ShowtimeId)
    );
END;
GO

IF NOT EXISTS (
    SELECT 1
    FROM sys.indexes
    WHERE name = 'IX_ShowtimeSeats_HoldCleanup'
      AND object_id = OBJECT_ID('dbo.ShowtimeSeats')
)
BEGIN
    CREATE INDEX IX_ShowtimeSeats_HoldCleanup
        ON dbo.ShowtimeSeats (Status, HoldExpiresAt)
        WHERE Status = 'HOLDING';
END;
GO

-- 1.6. Đơn đặt vé (com.cinema.shared.enums.BookingStatus & PaymentMethod)
IF OBJECT_ID('dbo.Bookings', 'U') IS NULL
BEGIN
    CREATE TABLE dbo.Bookings (
        BookingId      VARCHAR(50)    NOT NULL PRIMARY KEY,
        UserId         VARCHAR(50)    NOT NULL,
        ShowtimeId     VARCHAR(50)    NOT NULL,
        SeatIds        VARCHAR(500)   NULL,
        HeldByClientId VARCHAR(100)   NULL,
        TotalAmount    DECIMAL(18, 2) NOT NULL CHECK (TotalAmount >= 0),
        PaymentMethod  VARCHAR(20)    NOT NULL
                       CONSTRAINT CK_Bookings_PaymentMethod CHECK (PaymentMethod IN ('PAYOS', 'VNPAY', 'MOMO', 'MOCK')),
        Status         VARCHAR(20)    NOT NULL DEFAULT 'PENDING_PAYMENT'
                       CONSTRAINT CK_Bookings_Status CHECK (Status IN ('PENDING_PAYMENT', 'PAID', 'PAID_EXPIRED', 'CANCELLED', 'EXPIRED', 'FAILED')),
        CreatedAt      DATETIME2      NOT NULL DEFAULT SYSUTCDATETIME(),
        PaidAt         DATETIME2      NULL,

        CONSTRAINT FK_Bookings_Users     FOREIGN KEY (UserId)     REFERENCES dbo.Users(UserId),
        CONSTRAINT FK_Bookings_Showtimes FOREIGN KEY (ShowtimeId) REFERENCES dbo.Showtimes(ShowtimeId)
    );
END;
GO

-- 1.7. Vé điện tử đã xuất (com.cinema.shared.model.Ticket)
-- UQ_Tickets_Showtime_Seat bảo vệ lớp cuối ở DB chống bán 1 ghế thành 2 vé
IF OBJECT_ID('dbo.Tickets', 'U') IS NULL
BEGIN
    CREATE TABLE dbo.Tickets (
        TicketCode VARCHAR(64)    NOT NULL PRIMARY KEY,
        BookingId  VARCHAR(50)    NOT NULL,
        ShowtimeId VARCHAR(50)    NOT NULL,
        SeatId     VARCHAR(10)    NOT NULL,
        FinalPrice DECIMAL(18, 2) NOT NULL CHECK (FinalPrice >= 0),
        QrContent  VARCHAR(500)   NOT NULL,
        IssuedAt   DATETIME2      NOT NULL DEFAULT SYSUTCDATETIME(),

        CONSTRAINT FK_Tickets_Bookings      FOREIGN KEY (BookingId) REFERENCES dbo.Bookings(BookingId),
        CONSTRAINT FK_Tickets_ShowtimeSeats FOREIGN KEY (ShowtimeId, SeatId) REFERENCES dbo.ShowtimeSeats(ShowtimeId, SeatId),
        CONSTRAINT UQ_Tickets_Showtime_Seat UNIQUE (ShowtimeId, SeatId)
    );
END;
GO

-- 1.8. Lịch sử giao dịch cổng thanh toán
IF OBJECT_ID('dbo.Payments', 'U') IS NULL
BEGIN
    CREATE TABLE dbo.Payments (
        PaymentId       INT            IDENTITY(1,1) PRIMARY KEY,
        BookingId       VARCHAR(50)    NOT NULL,
        PaymentMethod   VARCHAR(20)    NOT NULL
                        CONSTRAINT CK_Payments_PaymentMethod CHECK (PaymentMethod IN ('PAYOS', 'VNPAY', 'MOMO', 'MOCK')),
        TransactionCode VARCHAR(100)   NULL,
        Amount          DECIMAL(18, 2) NOT NULL CHECK (Amount >= 0),
        Status          VARCHAR(20)    NOT NULL CHECK (Status IN ('PENDING', 'SUCCESS', 'FAILED')),
        RawResponse     NVARCHAR(MAX)  NULL,
        CreatedAt       DATETIME2      NOT NULL DEFAULT SYSUTCDATETIME(),

        CONSTRAINT FK_Payments_Bookings FOREIGN KEY (BookingId) REFERENCES dbo.Bookings(BookingId)
    );
END;
GO

-- ============================================================================
-- 2. ĐỒNG BỘ CỘT & RÀNG BUỘC CHO CSDL ĐÃ TẠO TỪ PHIÊN BẢN CŨ (IDEMPOTENT)
-- ============================================================================

-- 2.1. Bổ sung cột xác thực cho Users (nếu chạy trên DB cũ)
IF COL_LENGTH('dbo.Users', 'PasswordHash') IS NULL
BEGIN
    ALTER TABLE dbo.Users ADD PasswordHash VARCHAR(255) NULL;
END;
GO

IF COL_LENGTH('dbo.Users', 'Role') IS NULL
BEGIN
    ALTER TABLE dbo.Users ADD Role VARCHAR(20) NOT NULL CONSTRAINT DF_Users_Role DEFAULT 'CUSTOMER';
    ALTER TABLE dbo.Users ADD CONSTRAINT CK_Users_Role CHECK (Role IN ('CUSTOMER', 'ADMIN'));
END;
GO

-- 2.2. Bổ sung SeatIds & HeldByClientId cho Bookings (khôi phục đơn sau restart)
IF COL_LENGTH('dbo.Bookings', 'SeatIds') IS NULL
BEGIN
    ALTER TABLE dbo.Bookings ADD SeatIds VARCHAR(500) NULL;
END;
GO

IF COL_LENGTH('dbo.Bookings', 'HeldByClientId') IS NULL
BEGIN
    ALTER TABLE dbo.Bookings ADD HeldByClientId VARCHAR(100) NULL;
END;
GO

-- 2.3. Chuẩn hóa CHECK constraint Status (hỗ trợ PAID_EXPIRED) & PaymentMethod (hỗ trợ PAYOS)
DECLARE @BookingStatusConstraint NVARCHAR(128);
SELECT @BookingStatusConstraint = cc.name
FROM sys.check_constraints cc
JOIN sys.columns c ON cc.parent_object_id = c.object_id AND cc.parent_column_id = c.column_id
WHERE cc.parent_object_id = OBJECT_ID('dbo.Bookings') AND c.name = 'Status';

IF @BookingStatusConstraint IS NOT NULL AND @BookingStatusConstraint <> 'CK_Bookings_Status'
BEGIN
    EXEC('ALTER TABLE dbo.Bookings DROP CONSTRAINT [' + @BookingStatusConstraint + ']');
END;

IF NOT EXISTS (
    SELECT 1 FROM sys.check_constraints
    WHERE parent_object_id = OBJECT_ID('dbo.Bookings') AND name = 'CK_Bookings_Status'
)
BEGIN
    ALTER TABLE dbo.Bookings
        ADD CONSTRAINT CK_Bookings_Status
        CHECK (Status IN ('PENDING_PAYMENT', 'PAID', 'PAID_EXPIRED', 'CANCELLED', 'EXPIRED', 'FAILED'));
END;
GO

DECLARE @tables TABLE (TableName SYSNAME, TargetConstraint SYSNAME);
INSERT INTO @tables VALUES
    ('dbo.Bookings', 'CK_Bookings_PaymentMethod'),
    ('dbo.Payments', 'CK_Payments_PaymentMethod');

DECLARE @table SYSNAME, @target SYSNAME, @existing SYSNAME;
DECLARE pm_cursor CURSOR LOCAL FAST_FORWARD FOR SELECT TableName, TargetConstraint FROM @tables;
OPEN pm_cursor;
FETCH NEXT FROM pm_cursor INTO @table, @target;
WHILE @@FETCH_STATUS = 0
BEGIN
    SET @existing = NULL;
    SELECT @existing = cc.name
    FROM sys.check_constraints cc
    JOIN sys.columns c ON cc.parent_object_id = c.object_id AND cc.parent_column_id = c.column_id
    WHERE cc.parent_object_id = OBJECT_ID(@table) AND c.name = 'PaymentMethod';

    IF @existing IS NOT NULL AND @existing <> @target
    BEGIN
        EXEC('ALTER TABLE ' + @table + ' DROP CONSTRAINT [' + @existing + ']');
    END;

    IF NOT EXISTS (
        SELECT 1 FROM sys.check_constraints
        WHERE parent_object_id = OBJECT_ID(@table) AND name = @target
    )
    BEGIN
        EXEC('ALTER TABLE ' + @table + ' ADD CONSTRAINT [' + @target + '] CHECK (PaymentMethod IN (''PAYOS'', ''VNPAY'', ''MOMO'', ''MOCK''))');
    END;

    FETCH NEXT FROM pm_cursor INTO @table, @target;
END;
CLOSE pm_cursor;
DEALLOCATE pm_cursor;
GO

-- ============================================================================
-- 3. CHÈN DỮ LIỆU MẪU ĐẦY ĐỦ (IDEMPOTENT - CHẠY LẠI AN TOÀN)
-- ============================================================================

-- 3.1. Tài khoản khách hàng mẫu (mật khẩu mặc định: Demo@123)
-- Hash PBKDF2WithHmacSHA256 (65536 vòng, khớp PasswordHasher.java)
DECLARE @DemoPassHash  VARCHAR(255) = 'r1Ojyn/CsCEg7iwTL4aN7w==:wth0YFN5t7cOEc7KqtCDanNiNop2wLldGFvPuuvGkTE='; -- Demo@123
DECLARE @Demo2PassHash VARCHAR(255) = 'ypqC6rWeIIM+qZnTmmA9tw==:gB0hJtgS0ibYmF2OuMWR071aCOJq8kb7KMoohDhriyE='; -- Demo@123

IF NOT EXISTS (SELECT 1 FROM dbo.Users WHERE UserId = 'USR-01')
    INSERT INTO dbo.Users (UserId, FullName, Email, Phone, PasswordHash, Role)
    VALUES ('USR-01', N'Nguyễn Văn Hướng', 'huongnv@example.com', '0901234567', @DemoPassHash, 'CUSTOMER');

IF NOT EXISTS (SELECT 1 FROM dbo.Users WHERE UserId = 'USR-02')
    INSERT INTO dbo.Users (UserId, FullName, Email, Phone, PasswordHash, Role)
    VALUES ('USR-02', N'Trần Thị Bé', 'betr@example.com', '0987654321', @DemoPassHash, 'CUSTOMER');

UPDATE dbo.Users
SET PasswordHash = @DemoPassHash
WHERE UserId IN ('USR-01', 'USR-02') AND PasswordHash IS NULL;

IF NOT EXISTS (SELECT 1 FROM dbo.Users WHERE UserId = 'USR-DEMO1')
    INSERT INTO dbo.Users (UserId, FullName, Email, Phone, PasswordHash, Role)
    VALUES ('USR-DEMO1', N'Lê Minh Demo 1', 'demo1@cinema.vn', '0911000111', @DemoPassHash, 'CUSTOMER');

IF NOT EXISTS (SELECT 1 FROM dbo.Users WHERE UserId = 'USR-DEMO2')
    INSERT INTO dbo.Users (UserId, FullName, Email, Phone, PasswordHash, Role)
    VALUES ('USR-DEMO2', N'Phạm Lan Demo 2', 'demo2@cinema.vn', '0911000222', @Demo2PassHash, 'CUSTOMER');

-- Dọn tài khoản admin mẫu cũ nếu chưa phát sinh đơn đặt vé (quản trị trực tiếp trên Server Dashboard)
DELETE FROM dbo.Users
WHERE UserId = 'USR-ADMIN'
  AND NOT EXISTS (SELECT 1 FROM dbo.Bookings WHERE UserId = 'USR-ADMIN');
GO

-- 3.2. Danh sách Phim (6 phim)
IF NOT EXISTS (SELECT 1 FROM dbo.Movies WHERE MovieId = 'MOV-01')
    INSERT INTO dbo.Movies (MovieId, Title, Genre, DurationMinutes, AgeRating, PosterUrl, Description)
    VALUES ('MOV-01', N'Dune: Hành Tinh Cát - Phần 2', N'Khoa học viễn tưởng / Hành động', 166, 'T13', NULL,
            N'Paul Atreides hợp sức cùng Chani và người Fremen trong cuộc chiến trên hành tinh Arrakis.');

IF NOT EXISTS (SELECT 1 FROM dbo.Movies WHERE MovieId = 'MOV-02')
    INSERT INTO dbo.Movies (MovieId, Title, Genre, DurationMinutes, AgeRating, PosterUrl, Description)
    VALUES ('MOV-02', N'Mai', N'Tâm lý / Tình cảm', 131, 'T18', NULL,
            N'Câu chuyện về cuộc đời người phụ nữ tên Mai giữa nhịp sống Sài Gòn.');

IF NOT EXISTS (SELECT 1 FROM dbo.Movies WHERE MovieId = 'MOV-03')
    INSERT INTO dbo.Movies (MovieId, Title, Genre, DurationMinutes, AgeRating, PosterUrl, Description)
    VALUES ('MOV-03', N'Kung Fu Panda 4', N'Hoạt hình / Hài', 94, 'P', NULL,
            N'Po bước vào hành trình tìm kiếm Chiến binh Rồng kế nhiệm.');

IF NOT EXISTS (SELECT 1 FROM dbo.Movies WHERE MovieId = 'MOV-04')
    INSERT INTO dbo.Movies (MovieId, Title, Genre, DurationMinutes, AgeRating, PosterUrl, Description)
    VALUES ('MOV-04', N'Lật Mặt 7: Một Điều Ước', N'Gia đình / Tâm lý', 138, 'K', NULL,
            N'Câu chuyện cảm động về người mẹ 73 tuổi và năm người con trưởng thành.');

IF NOT EXISTS (SELECT 1 FROM dbo.Movies WHERE MovieId = 'MOV-05')
    INSERT INTO dbo.Movies (MovieId, Title, Genre, DurationMinutes, AgeRating, PosterUrl, Description)
    VALUES ('MOV-05', N'Interstellar (Chiếu lại IMAX)', N'Khoa học viễn tưởng / Chính kịch', 169, 'T13', NULL,
            N'Hành trình vượt hố đen tìm hành tinh mới cho nhân loại.');

IF NOT EXISTS (SELECT 1 FROM dbo.Movies WHERE MovieId = 'MOV-06')
    INSERT INTO dbo.Movies (MovieId, Title, Genre, DurationMinutes, AgeRating, PosterUrl, Description)
    VALUES ('MOV-06', N'Inside Out 2: Những Mảnh Ghép Cảm Xúc', N'Hoạt hình / Gia đình', 96, 'P', NULL,
            N'Riley bước vào tuổi thiếu niên với sự xuất hiện của các cảm xúc mới.');
GO

-- 3.3. Phòng chiếu (4 phòng)
IF NOT EXISTS (SELECT 1 FROM dbo.CinemaRooms WHERE RoomId = 'ROOM-01')
    INSERT INTO dbo.CinemaRooms (RoomId, RoomName, TotalRows, TotalCols)
    VALUES ('ROOM-01', N'Phòng Chiếu 01 (IMAX)', 5, 8);

IF NOT EXISTS (SELECT 1 FROM dbo.CinemaRooms WHERE RoomId = 'ROOM-02')
    INSERT INTO dbo.CinemaRooms (RoomId, RoomName, TotalRows, TotalCols)
    VALUES ('ROOM-02', N'Phòng Chiếu 02 (2D)', 4, 6);

IF NOT EXISTS (SELECT 1 FROM dbo.CinemaRooms WHERE RoomId = 'ROOM-03')
    INSERT INTO dbo.CinemaRooms (RoomId, RoomName, TotalRows, TotalCols)
    VALUES ('ROOM-03', N'Phòng Chiếu 03 (4DX)', 5, 8);

IF NOT EXISTS (SELECT 1 FROM dbo.CinemaRooms WHERE RoomId = 'ROOM-04')
    INSERT INTO dbo.CinemaRooms (RoomId, RoomName, TotalRows, TotalCols)
    VALUES ('ROOM-04', N'Phòng Chiếu 04 (VIP Gold)', 4, 6);
GO

-- 3.4. Suất chiếu (20 suất chiếu dùng ngày động theo GETDATE(), chạy lại sẽ tự gia hạn các suất đã qua giờ)
DECLARE @BaseDate DATETIME2(0) = CAST(CAST(GETDATE() AS DATE) AS DATETIME2(0));
DECLARE @ShowtimeSeed TABLE (
    ShowtimeId VARCHAR(50)    NOT NULL,
    MovieId    VARCHAR(50)    NOT NULL,
    RoomId     VARCHAR(50)    NOT NULL,
    StartTime  DATETIME2(0)   NOT NULL,
    BasePrice  DECIMAL(18, 2) NOT NULL
);

INSERT INTO @ShowtimeSeed (ShowtimeId, MovieId, RoomId, StartTime, BasePrice) VALUES
    ('ST-01', 'MOV-01', 'ROOM-01', DATEADD(MINUTE, 19 * 60 + 30, DATEADD(DAY, 1, @BaseDate)),  90000),
    ('ST-02', 'MOV-01', 'ROOM-01', DATEADD(MINUTE, 22 * 60 + 15, DATEADD(DAY, 1, @BaseDate)), 100000),
    ('ST-03', 'MOV-02', 'ROOM-02', DATEADD(MINUTE, 20 * 60 +  0, DATEADD(DAY, 1, @BaseDate)),  80000),
    ('ST-04', 'MOV-03', 'ROOM-02', DATEADD(MINUTE, 18 * 60 +  0, DATEADD(DAY, 2, @BaseDate)),  75000),
    ('ST-05', 'MOV-04', 'ROOM-03', DATEADD(MINUTE, 19 * 60 +  0, DATEADD(DAY, 2, @BaseDate)),  85000),
    ('ST-06', 'MOV-04', 'ROOM-04', DATEADD(MINUTE, 20 * 60 + 30, DATEADD(DAY, 3, @BaseDate)),  95000),
    ('ST-07', 'MOV-05', 'ROOM-01', DATEADD(MINUTE, 19 * 60 + 30, DATEADD(DAY, 3, @BaseDate)), 110000),
    ('ST-08', 'MOV-05', 'ROOM-03', DATEADD(MINUTE, 21 * 60 +  0, DATEADD(DAY, 4, @BaseDate)), 105000),
    ('ST-09', 'MOV-06', 'ROOM-02', DATEADD(MINUTE, 17 * 60 + 30, DATEADD(DAY, 4, @BaseDate)),  75000),
    ('ST-10', 'MOV-02', 'ROOM-04', DATEADD(MINUTE, 20 * 60 +  0, DATEADD(DAY, 4, @BaseDate)),  90000),
    ('ST-11', 'MOV-03', 'ROOM-02', DATEADD(MINUTE, 15 * 60 +  0, DATEADD(DAY, 1, @BaseDate)),  75000),
    ('ST-12', 'MOV-06', 'ROOM-04', DATEADD(MINUTE, 18 * 60 + 30, DATEADD(DAY, 1, @BaseDate)),  85000),
    ('ST-13', 'MOV-02', 'ROOM-03', DATEADD(MINUTE, 20 * 60 + 30, DATEADD(DAY, 1, @BaseDate)),  90000),
    ('ST-14', 'MOV-01', 'ROOM-01', DATEADD(MINUTE, 16 * 60 +  0, DATEADD(DAY, 2, @BaseDate)),  90000),
    ('ST-15', 'MOV-05', 'ROOM-01', DATEADD(MINUTE, 19 * 60 + 30, DATEADD(DAY, 2, @BaseDate)), 110000),
    ('ST-16', 'MOV-06', 'ROOM-04', DATEADD(MINUTE, 20 * 60 +  0, DATEADD(DAY, 2, @BaseDate)),  85000),
    ('ST-17', 'MOV-03', 'ROOM-02', DATEADD(MINUTE, 17 * 60 + 30, DATEADD(DAY, 3, @BaseDate)),  75000),
    ('ST-18', 'MOV-01', 'ROOM-03', DATEADD(MINUTE, 19 * 60 +  0, DATEADD(DAY, 3, @BaseDate)),  95000),
    ('ST-19', 'MOV-04', 'ROOM-04', DATEADD(MINUTE, 19 * 60 + 30, DATEADD(DAY, 5, @BaseDate)),  95000),
    ('ST-20', 'MOV-02', 'ROOM-01', DATEADD(MINUTE, 20 * 60 + 15, DATEADD(DAY, 5, @BaseDate)),  95000);

INSERT INTO dbo.Showtimes (ShowtimeId, MovieId, RoomId, StartTime, BasePrice)
SELECT s.ShowtimeId, s.MovieId, s.RoomId, s.StartTime, s.BasePrice
FROM @ShowtimeSeed s
WHERE NOT EXISTS (
    SELECT 1 FROM dbo.Showtimes t WHERE t.ShowtimeId = s.ShowtimeId
);

-- Nếu suất mẫu đã qua giờ chiếu hiện tại, tự dời sang lịch tương lai mới
UPDATE t
SET t.StartTime = s.StartTime
FROM dbo.Showtimes t
JOIN @ShowtimeSeed s ON t.ShowtimeId = s.ShowtimeId
WHERE t.StartTime <= GETDATE();
GO

-- 3.5. Tự sinh sơ đồ ghế cho tất cả các suất chiếu chưa có ghế (20 suất -> 640 ghế)
-- Quy ước: Hàng A-B: STANDARD (x1.0), Hàng C-D: VIP (x1.25), Hàng E: COUPLE (x2.0)
DECLARE @ShowtimeId VARCHAR(50), @TotalRows INT, @TotalCols INT, @BasePrice DECIMAL(18,2);

DECLARE st_full_cursor CURSOR LOCAL FAST_FORWARD FOR
    SELECT s.ShowtimeId, r.TotalRows, r.TotalCols, s.BasePrice
    FROM dbo.Showtimes s
    JOIN dbo.CinemaRooms r ON s.RoomId = r.RoomId
    WHERE NOT EXISTS (
        SELECT 1 FROM dbo.ShowtimeSeats ss WHERE ss.ShowtimeId = s.ShowtimeId
    );

OPEN st_full_cursor;
FETCH NEXT FROM st_full_cursor INTO @ShowtimeId, @TotalRows, @TotalCols, @BasePrice;

WHILE @@FETCH_STATUS = 0
BEGIN
    DECLARE @r INT = 0;
    WHILE @r < @TotalRows
    BEGIN
        DECLARE @RowLabel VARCHAR(5) = CHAR(65 + @r);
        DECLARE @SeatType VARCHAR(20) = CASE
            WHEN @r = 4 THEN 'COUPLE'
            WHEN @r >= 2 THEN 'VIP'
            ELSE 'STANDARD'
        END;
        DECLARE @Multiplier DECIMAL(5,2) = CASE @SeatType
            WHEN 'COUPLE' THEN 2.00
            WHEN 'VIP'    THEN 1.25
            ELSE 1.00
        END;

        DECLARE @c INT = 0;
        WHILE @c < @TotalCols
        BEGIN
            DECLARE @SeatId VARCHAR(10) = @RowLabel + CAST(@c + 1 AS VARCHAR(5));
            INSERT INTO dbo.ShowtimeSeats (
                ShowtimeId, SeatId, RowLabel, RowIndex, ColIndex,
                SeatType, Price, Status
            ) VALUES (
                @ShowtimeId, @SeatId, @RowLabel, @r, @c,
                @SeatType, ROUND(@BasePrice * @Multiplier, 0), 'AVAILABLE'
            );
            SET @c = @c + 1;
        END;
        SET @r = @r + 1;
    END;

    FETCH NEXT FROM st_full_cursor INTO @ShowtimeId, @TotalRows, @TotalCols, @BasePrice;
END;

CLOSE st_full_cursor;
DEALLOCATE st_full_cursor;
GO

-- 3.6. Đơn đặt vé + Vé điện tử + Thanh toán mẫu (PAYOS)
IF NOT EXISTS (SELECT 1 FROM dbo.Bookings WHERE BookingId = 'BK-DEMO-01')
BEGIN
    UPDATE dbo.ShowtimeSeats
    SET Status = 'BOOKED', HeldByClientId = NULL, HoldExpiresAt = NULL
    WHERE ShowtimeId = 'ST-01' AND SeatId IN ('C4', 'C5');

    INSERT INTO dbo.Bookings (BookingId, UserId, ShowtimeId, SeatIds, HeldByClientId, TotalAmount, PaymentMethod, Status, CreatedAt, PaidAt)
    VALUES ('BK-DEMO-01', 'USR-01', 'ST-01', 'C4,C5', 'CLI-SEED-01', 225000, 'PAYOS', 'PAID', SYSUTCDATETIME(), SYSUTCDATETIME());

    INSERT INTO dbo.Tickets (TicketCode, BookingId, ShowtimeId, SeatId, FinalPrice, QrContent)
    VALUES
        ('TK-DEMO-01A', 'BK-DEMO-01', 'ST-01', 'C4', 112500, 'CINEMA|TK-DEMO-01A|BK-DEMO-01|ST-01|C4'),
        ('TK-DEMO-01B', 'BK-DEMO-01', 'ST-01', 'C5', 112500, 'CINEMA|TK-DEMO-01B|BK-DEMO-01|ST-01|C5');

    INSERT INTO dbo.Payments (BookingId, PaymentMethod, TransactionCode, Amount, Status, RawResponse)
    VALUES ('BK-DEMO-01', 'PAYOS', 'PAYOS-DEMO-01', 225000, 'SUCCESS', 'SEEDED_DEMO_PAYMENT');
END;

IF NOT EXISTS (SELECT 1 FROM dbo.Bookings WHERE BookingId = 'BK-DEMO-02')
BEGIN
    UPDATE dbo.ShowtimeSeats
    SET Status = 'BOOKED', HeldByClientId = NULL, HoldExpiresAt = NULL
    WHERE ShowtimeId = 'ST-05' AND SeatId IN ('B3', 'B4');

    INSERT INTO dbo.Bookings (BookingId, UserId, ShowtimeId, SeatIds, HeldByClientId, TotalAmount, PaymentMethod, Status, CreatedAt, PaidAt)
    VALUES ('BK-DEMO-02', 'USR-DEMO1', 'ST-05', 'B3,B4', 'CLI-SEED-02', 170000, 'PAYOS', 'PAID', SYSUTCDATETIME(), SYSUTCDATETIME());

    INSERT INTO dbo.Tickets (TicketCode, BookingId, ShowtimeId, SeatId, FinalPrice, QrContent)
    VALUES
        ('TK-DEMO-02A', 'BK-DEMO-02', 'ST-05', 'B3', 85000, 'CINEMA|TK-DEMO-02A|BK-DEMO-02|ST-05|B3'),
        ('TK-DEMO-02B', 'BK-DEMO-02', 'ST-05', 'B4', 85000, 'CINEMA|TK-DEMO-02B|BK-DEMO-02|ST-05|B4');

    INSERT INTO dbo.Payments (BookingId, PaymentMethod, TransactionCode, Amount, Status, RawResponse)
    VALUES ('BK-DEMO-02', 'PAYOS', 'PAYOS-DEMO-02', 170000, 'SUCCESS', 'SEEDED_DEMO_PAYMENT');
END;

UPDATE dbo.Bookings SET PaymentMethod = 'PAYOS' WHERE BookingId LIKE 'BK-DEMO-%' AND PaymentMethod <> 'PAYOS';
UPDATE dbo.Payments SET PaymentMethod = 'PAYOS' WHERE BookingId LIKE 'BK-DEMO-%' AND PaymentMethod <> 'PAYOS';
GO

-- 4. Kiểm tra nhanh số lượng bản ghi của toàn bộ 8 bảng
SELECT 'Users'         AS TableName, COUNT(*) AS [RowCount] FROM dbo.Users
UNION ALL SELECT 'Movies',        COUNT(*) FROM dbo.Movies
UNION ALL SELECT 'CinemaRooms',   COUNT(*) FROM dbo.CinemaRooms
UNION ALL SELECT 'Showtimes',     COUNT(*) FROM dbo.Showtimes
UNION ALL SELECT 'ShowtimeSeats', COUNT(*) FROM dbo.ShowtimeSeats
UNION ALL SELECT 'Bookings',      COUNT(*) FROM dbo.Bookings
UNION ALL SELECT 'Tickets',       COUNT(*) FROM dbo.Tickets
UNION ALL SELECT 'Payments',      COUNT(*) FROM dbo.Payments;
GO


