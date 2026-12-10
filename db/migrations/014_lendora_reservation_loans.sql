USE borrower_db;

CREATE TABLE IF NOT EXISTS lendora_loan (
    reservation_id BIGINT NOT NULL,
    quantity BIGINT NOT NULL,
    cash_collateral DECIMAL(24,6) NOT NULL,
    maturity_at DATETIME(6) NULL,
    status VARCHAR(32) NOT NULL,
    collateral_status VARCHAR(16) NOT NULL,
    decision_version BIGINT NOT NULL,
    collateral_version BIGINT NOT NULL,
    reason VARCHAR(500) NULL,
    collateral_reason VARCHAR(500) NULL,
    PRIMARY KEY (reservation_id),
    CONSTRAINT fk_lendora_loan_reservation FOREIGN KEY (reservation_id) REFERENCES lendora_reservation (locate_id)
);
