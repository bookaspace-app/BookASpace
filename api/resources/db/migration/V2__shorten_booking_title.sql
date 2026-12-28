-- The longest title a request may have is 100 characters, so the column holds no more
ALTER TABLE bookings MODIFY COLUMN title VARCHAR(100) NOT NULL;
