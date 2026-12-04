
-- POC-03 fictional test data
-- Execute only on a newly created, empty POC database.

USE jobridge_attendance_poc;

SET NAMES utf8mb4;

INSERT INTO poc_users
    (id, name, status, version, created_at, updated_at)
VALUES
    (1, 'テスト利用者A', 'ACTIVE', 1,
        1796348922548, 1796348922548),

    (2, 'テスト利用者B', 'ACTIVE', 1,
        1796348922548, 1796348922548),

    (3, 'テスト利用者C', 'INACTIVE', 1,
        1796348922548, 1796348922548);
