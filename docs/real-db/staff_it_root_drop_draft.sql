-- QR-IMPL08 DRAFT (NOT APPLIED). Removes ONLY the disposable staff test schema and its two accounts. Needs its own approval (E-type, destructive).
DROP DATABASE jobridge_attendance_staff_it;
DROP USER 'jobridge_staff_it_admin'@'localhost';
DROP USER 'jobridge_staff_it_app'@'localhost';
