CREATE TABLE IF NOT EXISTS lendora_return (
    return_id BIGINT NOT NULL AUTO_INCREMENT,
    loan_id BIGINT NOT NULL,
    request_reference VARCHAR(80) NOT NULL,
    quantity BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    requested_at DATETIME(6) NOT NULL,
    decided_at DATETIME(6) NULL,
    decision_reference VARCHAR(500) NULL,
    PRIMARY KEY (return_id),
    CONSTRAINT uq_lendora_return_request UNIQUE (loan_id, request_reference),
    CONSTRAINT fk_lendora_return_loan FOREIGN KEY (loan_id) REFERENCES lendora_loan (reservation_id)
);

-- A standard startup may already have initialized the integration entities through Hibernate.
SET @lendora_return_fk_sql = IF(EXISTS (
    SELECT 1 FROM information_schema.key_column_usage
    WHERE table_schema = DATABASE() AND table_name = 'lendora_return'
      AND column_name = 'loan_id' AND referenced_table_schema = DATABASE()
      AND referenced_table_name = 'lendora_loan' AND referenced_column_name = 'reservation_id'
), 'DO 0', 'ALTER TABLE lendora_return ADD CONSTRAINT fk_lendora_return_loan FOREIGN KEY (loan_id) REFERENCES lendora_loan (reservation_id)');
PREPARE lendora_return_fk FROM @lendora_return_fk_sql;
EXECUTE lendora_return_fk;
DEALLOCATE PREPARE lendora_return_fk;

SET @lendora_released_cash_sql = IF(EXISTS (
    SELECT 1 FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'lendora_loan' AND column_name = 'released_cash'
), 'DO 0', 'ALTER TABLE lendora_loan ADD COLUMN released_cash DECIMAL(24,6) NOT NULL DEFAULT 0');
PREPARE lendora_released_cash FROM @lendora_released_cash_sql;
EXECUTE lendora_released_cash;
DEALLOCATE PREPARE lendora_released_cash;
