ALTER TABLE contracts ADD COLUMN client_id VARCHAR(40) NOT NULL DEFAULT '';

CREATE TABLE pilot_instance (
 id TINYINT PRIMARY KEY,
 client_id VARCHAR(40) NOT NULL,
 CONSTRAINT pilot_instance_singleton CHECK (id=1)
) ENGINE=InnoDB;
