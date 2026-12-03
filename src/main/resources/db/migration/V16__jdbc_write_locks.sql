CREATE TABLE jdbc_write_lock (
    lock_name VARCHAR(64) PRIMARY KEY
);

INSERT INTO jdbc_write_lock (lock_name) VALUES ('demand_template'), ('admin_membership');
