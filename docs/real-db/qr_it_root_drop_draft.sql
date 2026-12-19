-- QR-IMPL05 DRAFT (NOT APPLIED). Removes ONLY the disposable QR test schema and its two accounts. Needs its own approval (E-type, destructive).
DROP DATABASE jobridge_attendance_qr_it;
DROP USER 'jobridge_qr_it_admin'@'localhost';
DROP USER 'jobridge_qr_it_app'@'localhost';
