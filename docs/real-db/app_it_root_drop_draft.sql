-- QR-IMPL15 DRAFT (NOT APPLIED). Removes ONLY the disposable app test schema and its two accounts. Needs its own approval (E-type, destructive).
DROP DATABASE jobridge_attendance_app_it;
DROP USER 'jobridge_app_it_admin'@'localhost';
DROP USER 'jobridge_app_it_app'@'localhost';
