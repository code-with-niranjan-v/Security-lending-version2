USE borrower_db;

CREATE TABLE IF NOT EXISTS lendora_reservation (
    locate_id BIGINT NOT NULL,
    requested_quantity BIGINT NOT NULL,
    approved_quantity BIGINT NULL,
    status VARCHAR(16) NOT NULL,
    decision_version BIGINT NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    reason VARCHAR(500) NULL,
    PRIMARY KEY (locate_id),
    CONSTRAINT fk_lendora_reservation_locate FOREIGN KEY (locate_id) REFERENCES locate_request (locate_id)
);
