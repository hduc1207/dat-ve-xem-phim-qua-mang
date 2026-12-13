USE CinemaBookingDB;
GO

-- ====================================================================
-- BỔ SUNG DỮ LIỆU DEMO CHO TOÀN BỘ 8 BẢNG (IDEMPOTENT - CHẠY LẠI AN TOÀN)
-- ====================================================================

-- 1. Tài khoản sẵn sàng đăng nhập trên Console (mật khẩu mẫu đều là Demo@123 / Admin@123)
-- Hash PBKDF2WithHmacSHA256 (65536 vòng, khớp PasswordHasher.java)
DECLARE @DemoPassHash  VARCHAR(255) = 'r1Ojyn/CsCEg7iwTL4aN7w==:wth0YFN5t7cOEc7KqtCDanNiNop2wLldGFvPuuvGkTE='; -- Demo@123
DECLARE @Demo2PassHash VARCHAR(255) = 'ypqC6rWeIIM+qZnTmmA9tw==:gB0hJtgS0ibYmF2OuMWR071aCOJq8kb7KMoohDhriyE='; -- Demo@123
DECLARE @AdminPassHash VARCHAR(255) = '5Ss8ZQmkMchdI4IR5c+27g==:fVBbbfAoJMglmO5buRjYbTyNCuEaLSF9nukGP8GwoF0='; -- Admin@123

UPDATE dbo.Users
SET PasswordHash = @DemoPassHash
WHERE UserId IN ('USR-01', 'USR-02') AND PasswordHash IS NULL;

IF NOT EXISTS (SELECT 1 FROM dbo.Users WHERE UserId = 'USR-DEMO1')
BEGIN
    INSERT INTO dbo.Users (UserId, FullName, Email, Phone, PasswordHash, Role)
    VALUES ('USR-DEMO1', N'Lê Minh Demo 1', 'demo1@cinema.vn', '0911000111', @DemoPassHash, 'CUSTOMER');
END;

IF NOT EXISTS (SELECT 1 FROM dbo.Users WHERE UserId = 'USR-DEMO2')
BEGIN
    INSERT INTO dbo.Users (UserId, FullName, Email, Phone, PasswordHash, Role)
    VALUES ('USR-DEMO2', N'Phạm Lan Demo 2', 'demo2@cinema.vn', '0911000222', @Demo2PassHash, 'CUSTOMER');
END;

IF NOT EXISTS (SELECT 1 FROM dbo.Users WHERE UserId = 'USR-ADMIN')
BEGIN
    INSERT INTO dbo.Users (UserId, FullName, Email, Phone, PasswordHash, Role)
    VALUES ('USR-ADMIN', N'Quản Trị Rạp Phim', 'admin@cinema.vn', '0900999888', @AdminPassHash, 'ADMIN');
END;
GO

-- 2. Bổ sung Phim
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

-- 3. Bổ sung Phòng chiếu
IF NOT EXISTS (SELECT 1 FROM dbo.CinemaRooms WHERE RoomId = 'ROOM-03')
    INSERT INTO dbo.CinemaRooms (RoomId, RoomName, TotalRows, TotalCols)
    VALUES ('ROOM-03', N'Phòng Chiếu 03 (4DX)', 5, 8);

IF NOT EXISTS (SELECT 1 FROM dbo.CinemaRooms WHERE RoomId = 'ROOM-04')
    INSERT INTO dbo.CinemaRooms (RoomId, RoomName, TotalRows, TotalCols)
    VALUES ('ROOM-04', N'Phòng Chiếu 04 (VIP Gold)', 4, 6);
GO

-- 4. Bổ sung Suất chiếu
IF NOT EXISTS (SELECT 1 FROM dbo.Showtimes WHERE ShowtimeId = 'ST-05')
    INSERT INTO dbo.Showtimes (ShowtimeId, MovieId, RoomId, StartTime, BasePrice)
    VALUES ('ST-05', 'MOV-04', 'ROOM-03', '2026-12-25 19:00:00', 85000);

IF NOT EXISTS (SELECT 1 FROM dbo.Showtimes WHERE ShowtimeId = 'ST-06')
    INSERT INTO dbo.Showtimes (ShowtimeId, MovieId, RoomId, StartTime, BasePrice)
    VALUES ('ST-06', 'MOV-04', 'ROOM-04', '2026-12-26 20:30:00', 95000);

IF NOT EXISTS (SELECT 1 FROM dbo.Showtimes WHERE ShowtimeId = 'ST-07')
    INSERT INTO dbo.Showtimes (ShowtimeId, MovieId, RoomId, StartTime, BasePrice)
    VALUES ('ST-07', 'MOV-05', 'ROOM-01', '2026-12-26 19:30:00', 110000);

IF NOT EXISTS (SELECT 1 FROM dbo.Showtimes WHERE ShowtimeId = 'ST-08')
    INSERT INTO dbo.Showtimes (ShowtimeId, MovieId, RoomId, StartTime, BasePrice)
    VALUES ('ST-08', 'MOV-05', 'ROOM-03', '2026-12-27 21:00:00', 105000);

IF NOT EXISTS (SELECT 1 FROM dbo.Showtimes WHERE ShowtimeId = 'ST-09')
    INSERT INTO dbo.Showtimes (ShowtimeId, MovieId, RoomId, StartTime, BasePrice)
    VALUES ('ST-09', 'MOV-06', 'ROOM-02', '2026-12-27 17:30:00', 75000);

IF NOT EXISTS (SELECT 1 FROM dbo.Showtimes WHERE ShowtimeId = 'ST-10')
    INSERT INTO dbo.Showtimes (ShowtimeId, MovieId, RoomId, StartTime, BasePrice)
    VALUES ('ST-10', 'MOV-02', 'ROOM-04', '2026-12-27 20:00:00', 90000);
GO

-- 5. Tự sinh sơ đồ ghế cho toàn bộ các suất chiếu chưa có ghế trong dbo.ShowtimeSeats
DECLARE @ShowtimeId VARCHAR(50), @TotalRows INT, @TotalCols INT, @BasePrice DECIMAL(18,2);

DECLARE st_new_cursor CURSOR LOCAL FAST_FORWARD FOR
    SELECT s.ShowtimeId, r.TotalRows, r.TotalCols, s.BasePrice
    FROM dbo.Showtimes s
    JOIN dbo.CinemaRooms r ON s.RoomId = r.RoomId
    WHERE NOT EXISTS (
        SELECT 1 FROM dbo.ShowtimeSeats ss WHERE ss.ShowtimeId = s.ShowtimeId
    );

OPEN st_new_cursor;
FETCH NEXT FROM st_new_cursor INTO @ShowtimeId, @TotalRows, @TotalCols, @BasePrice;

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

    FETCH NEXT FROM st_new_cursor INTO @ShowtimeId, @TotalRows, @TotalCols, @BasePrice;
END

CLOSE st_new_cursor;
DEALLOCATE st_new_cursor;
GO

-- 6. Bổ sung Đơn đặt vé mẫu (Bookings + Tickets + Payments) và đánh dấu ghế đã bán [X]
IF NOT EXISTS (SELECT 1 FROM dbo.Bookings WHERE BookingId = 'BK-DEMO-01')
BEGIN
    UPDATE dbo.ShowtimeSeats
    SET Status = 'BOOKED', HeldByClientId = NULL, HoldExpiresAt = NULL
    WHERE ShowtimeId = 'ST-01' AND SeatId IN ('C4', 'C5');

    INSERT INTO dbo.Bookings (BookingId, UserId, ShowtimeId, SeatIds, HeldByClientId, TotalAmount, PaymentMethod, Status, CreatedAt, PaidAt)
    VALUES ('BK-DEMO-01', 'USR-01', 'ST-01', 'C4,C5', 'CLI-SEED-01', 225000, 'MOCK', 'PAID', SYSUTCDATETIME(), SYSUTCDATETIME());

    INSERT INTO dbo.Tickets (TicketCode, BookingId, ShowtimeId, SeatId, FinalPrice, QrContent)
    VALUES
        ('TK-DEMO-01A', 'BK-DEMO-01', 'ST-01', 'C4', 112500, 'CINEMA|TK-DEMO-01A|BK-DEMO-01|ST-01|C4'),
        ('TK-DEMO-01B', 'BK-DEMO-01', 'ST-01', 'C5', 112500, 'CINEMA|TK-DEMO-01B|BK-DEMO-01|ST-01|C5');

    INSERT INTO dbo.Payments (BookingId, PaymentMethod, TransactionCode, Amount, Status, RawResponse)
    VALUES ('BK-DEMO-01', 'MOCK', 'MOCK-BK-DEMO-01', 225000, 'SUCCESS', 'SEEDED_DEMO_PAYMENT');
END;

IF NOT EXISTS (SELECT 1 FROM dbo.Bookings WHERE BookingId = 'BK-DEMO-02')
BEGIN
    UPDATE dbo.ShowtimeSeats
    SET Status = 'BOOKED', HeldByClientId = NULL, HoldExpiresAt = NULL
    WHERE ShowtimeId = 'ST-05' AND SeatId IN ('B3', 'B4');

    INSERT INTO dbo.Bookings (BookingId, UserId, ShowtimeId, SeatIds, HeldByClientId, TotalAmount, PaymentMethod, Status, CreatedAt, PaidAt)
    VALUES ('BK-DEMO-02', 'USR-DEMO1', 'ST-05', 'B3,B4', 'CLI-SEED-02', 170000, 'VNPAY', 'PAID', SYSUTCDATETIME(), SYSUTCDATETIME());

    INSERT INTO dbo.Tickets (TicketCode, BookingId, ShowtimeId, SeatId, FinalPrice, QrContent)
    VALUES
        ('TK-DEMO-02A', 'BK-DEMO-02', 'ST-05', 'B3', 85000, 'CINEMA|TK-DEMO-02A|BK-DEMO-02|ST-05|B3'),
        ('TK-DEMO-02B', 'BK-DEMO-02', 'ST-05', 'B4', 85000, 'CINEMA|TK-DEMO-02B|BK-DEMO-02|ST-05|B4');

    INSERT INTO dbo.Payments (BookingId, PaymentMethod, TransactionCode, Amount, Status, RawResponse)
    VALUES ('BK-DEMO-02', 'VNPAY', 'VNP-DEMO-998877', 170000, 'SUCCESS', 'SEEDED_VNPAY_SAMPLE');
END;
GO

-- 7. Kiểm tra lại số lượng bản ghi của toàn bộ 8 bảng
SELECT 'Users'         AS TableName, COUNT(*) AS RowCount FROM dbo.Users
UNION ALL SELECT 'Movies',        COUNT(*) FROM dbo.Movies
UNION ALL SELECT 'CinemaRooms',   COUNT(*) FROM dbo.CinemaRooms
UNION ALL SELECT 'Showtimes',     COUNT(*) FROM dbo.Showtimes
UNION ALL SELECT 'ShowtimeSeats', COUNT(*) FROM dbo.ShowtimeSeats
UNION ALL SELECT 'Bookings',      COUNT(*) FROM dbo.Bookings
UNION ALL SELECT 'Tickets',       COUNT(*) FROM dbo.Tickets
UNION ALL SELECT 'Payments',      COUNT(*) FROM dbo.Payments;
GO
