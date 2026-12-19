-- QR-IMPL23 DRAFT (NOT APPLIED). Removes ONLY the local-integration schema and its two accounts. Needs its own approval, not before the integration is finished.
DROP DATABASE IF EXISTS jobridge_attendance_local_it;
DROP USER IF EXISTS 'jobridge_local_it_app'@'localhost';
DROP USER IF EXISTS 'jobridge_local_it_admin'@'localhost';
-- QR-IMPL27: the same three statements are used for the SCHOOL XAMPP server (only after the school's individual confirmation). The home-only restore schema below is not created at school.
-- DROP DATABASE IF EXISTS jobridge_attendance_local_it_restore;   -- HOME ONLY, part of approval E (not applied)
