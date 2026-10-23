ALTER TABLE contracts
 ADD COLUMN source_channel VARCHAR(12),
 ADD COLUMN authorization_reference VARCHAR(80),
 ADD COLUMN retention_until DATE,
 ADD CONSTRAINT contract_source_channel CHECK (source_channel IS NULL OR source_channel IN ('manual','docx'));

CREATE INDEX contracts_retention ON contracts(retention_until);
