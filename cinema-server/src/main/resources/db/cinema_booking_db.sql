CREATE DATABASE CinemaBookingDB;

USE CinemaBookingDB;
GO

-- Bảng Khách hàng (com.cinema.shared.model.User)
CREATE TABLE dbo.Users (
    UserId       VARCHAR(50)   NOT NULL PRIMARY KEY,
    FullName     NVARCHAR(100) NOT NULL,
    Email        VARCHAR(150)  NOT NULL UNIQUE,
    Phone        VARCHAR(20)   NOT NULL,
    PasswordHash VARCHAR(255)  NULL,
    Role         VARCHAR(20)   NOT NULL DEFAULT 'CUSTOMER' CHECK (Role IN ('CUSTOMER', 'ADMIN')),
    CreatedAt    DATETIME2     NOT NULL DEFAULT SYSUTCDATETIME()
);
GO

-- Bảng Phim (com.cinema.shared.model.Movie)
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
GO

-- Bảng Phòng chiếu (com.cinema.shared.model.CinemaRoom)
CREATE TABLE dbo.CinemaRooms (
    RoomId    VARCHAR(50)   NOT NULL PRIMARY KEY,
    RoomName  NVARCHAR(100) NOT NULL,
    TotalRows INT           NOT NULL CHECK (TotalRows > 0),
    TotalCols INT           NOT NULL CHECK (TotalCols > 0)
);
GO

-- Bảng Suất chiếu (com.cinema.shared.model.Showtime)
CREATE TABLE dbo.Showtimes (
    ShowtimeId VARCHAR(50)    NOT NULL PRIMARY KEY,
    MovieId    VARCHAR(50)    NOT NULL,
    RoomId     VARCHAR(50)    NOT NULL,
    StartTime  DATETIME2      NOT NULL,
    BasePrice  DECIMAL(18, 2) NOT NULL CHECK (BasePrice >= 0),

    CONSTRAINT FK_Showtimes_Movies FOREIGN KEY (MovieId) REFERENCES dbo.Movies(MovieId),
    CONSTRAINT FK_Showtimes_Rooms  FOREIGN KEY (RoomId)  REFERENCES dbo.CinemaRooms(RoomId)
);
GO

-- Bảng Ghế theo từng suất chiếu (com.cinema.shared.model.Seat)
-- Khóa chính (ShowtimeId, SeatId) đảm bảo không trùng mã ghế trong cùng suất chiếu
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
GO

CREATE INDEX IX_ShowtimeSeats_HoldCleanup
    ON dbo.ShowtimeSeats (Status, HoldExpiresAt)
    WHERE Status = 'HOLDING';
GO

-- Bảng Đơn đặt vé (com.cinema.shared.enums.BookingStatus & PaymentMethod)
CREATE TABLE dbo.Bookings (
    BookingId      VARCHAR(50)    NOT NULL PRIMARY KEY,
    UserId         VARCHAR(50)    NOT NULL,
    ShowtimeId     VARCHAR(50)    NOT NULL,
    SeatIds        VARCHAR(500)   NULL,
    HeldByClientId VARCHAR(100)   NULL,
    TotalAmount    DECIMAL(18, 2) NOT NULL CHECK (TotalAmount >= 0),
    PaymentMethod  VARCHAR(20)    NOT NULL CHECK (PaymentMethod IN ('PAYOS', 'VNPAY', 'MOMO', 'MOCK')),
    Status         VARCHAR(20)    NOT NULL DEFAULT 'PENDING_PAYMENT'
                   CHECK (Status IN ('PENDING_PAYMENT', 'PAID', 'PAID_EXPIRED', 'CANCELLED', 'EXPIRED', 'FAILED')),
    CreatedAt      DATETIME2      NOT NULL DEFAULT SYSUTCDATETIME(),
    PaidAt         DATETIME2      NULL,

    CONSTRAINT FK_Bookings_Users     FOREIGN KEY (UserId)     REFERENCES dbo.Users(UserId),
    CONSTRAINT FK_Bookings_Showtimes FOREIGN KEY (ShowtimeId) REFERENCES dbo.Showtimes(ShowtimeId)
);
GO

-- Bảng Vé điện tử đã xuất (com.cinema.shared.model.Ticket)
-- UQ_Tickets_Showtime_Seat bảo vệ lớp cuối ở DB chống bán 1 ghế thành 2 vé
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
GO

-- Bảng Lịch sử giao dịch cổng thanh toán
CREATE TABLE dbo.Payments (
    PaymentId       INT            IDENTITY(1,1) PRIMARY KEY,
    BookingId       VARCHAR(50)    NOT NULL,
    PaymentMethod   VARCHAR(20)    NOT NULL CHECK (PaymentMethod IN ('PAYOS', 'VNPAY', 'MOMO', 'MOCK')),
    TransactionCode VARCHAR(100)   NULL,
    Amount          DECIMAL(18, 2) NOT NULL CHECK (Amount >= 0),
    Status          VARCHAR(20)    NOT NULL CHECK (Status IN ('PENDING', 'SUCCESS', 'FAILED')),
    RawResponse     NVARCHAR(MAX)  NULL,
    CreatedAt       DATETIME2      NOT NULL DEFAULT SYSUTCDATETIME(),

    CONSTRAINT FK_Payments_Bookings FOREIGN KEY (BookingId) REFERENCES dbo.Bookings(BookingId)
);
GO

-- ====================================================================
-- 3. CHÈN DỮ LIỆU MẪU (MOCK DATA)
-- ====================================================================

INSERT INTO dbo.Users (UserId, FullName, Email, Phone) VALUES
('USR-01', N'Nguyễn Văn Hướng', 'huongnv@example.com', '0901234567'),
('USR-02', N'Trần Thị Bé',      'betr@example.com',    '0987654321');
GO

INSERT INTO dbo.Movies (MovieId, Title, Genre, DurationMinutes, AgeRating, PosterUrl, Description) VALUES
('MOV-01', N'Dune: Hành Tinh Cát - Phần 2', N'Khoa học viễn tưởng / Hành động', 166, 'T13', NULL,
 N'Paul Atreides hợp sức cùng Chani và người Fremen trong cuộc chiến trên hành tinh Arrakis.'),
('MOV-02', N'Mai', N'Tâm lý / Tình cảm', 131, 'T18', NULL,
 N'Câu chuyện về cuộc đời người phụ nữ tên Mai giữa nhịp sống Sài Gòn.'),
('MOV-03', N'Kung Fu Panda 4', N'Hoạt hình / Hài', 94, 'P', NULL,
 N'Po bước vào hành trình tìm kiếm Chiến binh Rồng kế nhiệm.');
GO

INSERT INTO dbo.CinemaRooms (RoomId, RoomName, TotalRows, TotalCols) VALUES
('ROOM-01', N'Phòng Chiếu 01 (IMAX)', 5, 8),
('ROOM-02', N'Phòng Chiếu 02 (2D)',   4, 6);
GO

INSERT INTO dbo.Showtimes (ShowtimeId, MovieId, RoomId, StartTime, BasePrice) VALUES
('ST-01', 'MOV-01', 'ROOM-01', '2026-12-24 19:30:00', 90000),
('ST-02', 'MOV-01', 'ROOM-01', '2026-12-24 22:15:00', 100000),
('ST-03', 'MOV-02', 'ROOM-02', '2026-12-24 20:00:00', 80000),
('ST-04', 'MOV-03', 'ROOM-02', '2026-12-25 18:00:00', 75000);
GO

-- Tự động sinh sơ đồ ghế cho tất cả các suất chiếu
-- Quy ước: Hàng A-B: STANDARD (x1.0), Hàng C-D: VIP (x1.25), Hàng E: COUPLE (x2.0)
DECLARE @ShowtimeId VARCHAR(50), @TotalRows INT, @TotalCols INT, @BasePrice DECIMAL(18,2);

DECLARE st_cursor CURSOR LOCAL FAST_FORWARD FOR
    SELECT s.ShowtimeId, r.TotalRows, r.TotalCols, s.BasePrice
    FROM dbo.Showtimes s
    JOIN dbo.CinemaRooms r ON s.RoomId = r.RoomId;

OPEN st_cursor;
FETCH NEXT FROM st_cursor INTO @ShowtimeId, @TotalRows, @TotalCols, @BasePrice;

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
        END
        SET @r = @r + 1;
    END

    FETCH NEXT FROM st_cursor INTO @ShowtimeId, @TotalRows, @TotalCols, @BasePrice;
END

CLOSE st_cursor;
DEALLOCATE st_cursor;
GO

-- Kiểm tra nhanh số lượng dữ liệu sau khi khởi tạo
SELECT 'Movies' AS TableName, COUNT(*) AS [RowCount] FROM dbo.Movies
UNION ALL SELECT 'CinemaRooms', COUNT(*) FROM dbo.CinemaRooms
UNION ALL SELECT 'Showtimes', COUNT(*) FROM dbo.Showtimes
UNION ALL SELECT 'ShowtimeSeats', COUNT(*) FROM dbo.ShowtimeSeats;
GO

select * from Users;