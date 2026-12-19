-- QR-IMPL25 DRAFT (NOT APPLIED). Needs its own approval. Run ONCE as the MariaDB root account on the home PC (127.0.0.1:3307).
-- Creates an EMPTY, disposable schema used only to prove that a backup can be restored. It never holds production data and is not used by the application.
-- The setup account of the local integration schema gets rights on this restore schema only.
CREATE DATABASE jobridge_attendance_local_it_restore CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
GRANT CREATE, ALTER, DROP, INDEX, REFERENCES, TRIGGER, SELECT, INSERT, UPDATE, DELETE ON jobridge_attendance_local_it_restore.* TO 'jobridge_local_it_admin'@'localhost';
