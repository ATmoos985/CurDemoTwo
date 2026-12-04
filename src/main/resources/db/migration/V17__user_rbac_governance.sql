ALTER TABLE sys_user ADD COLUMN is_super_admin BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE sys_user ADD COLUMN roles_json LONGTEXT;
ALTER TABLE sys_user ADD COLUMN permissions_json LONGTEXT;
ALTER TABLE sys_user ADD COLUMN department VARCHAR(128);
ALTER TABLE sys_user ADD COLUMN phone VARCHAR(64);
ALTER TABLE sys_user ADD COLUMN must_change_password BOOLEAN NOT NULL DEFAULT FALSE;

UPDATE sys_user SET is_super_admin = TRUE WHERE username = 'admin';
