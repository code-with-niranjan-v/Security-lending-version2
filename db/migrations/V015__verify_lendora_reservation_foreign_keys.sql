-- Hibernate may have created these tables before Flyway managed them.
SET @lendora_reservation_fk_sql = IF(EXISTS (
    SELECT 1 FROM information_schema.key_column_usage
    WHERE table_schema = DATABASE() AND table_name = 'lendora_reservation'
      AND column_name = 'locate_id' AND referenced_table_schema = DATABASE()
      AND referenced_table_name = 'locate_request' AND referenced_column_name = 'locate_id'
), 'DO 0', 'ALTER TABLE lendora_reservation ADD CONSTRAINT fk_lendora_reservation_locate FOREIGN KEY (locate_id) REFERENCES locate_request (locate_id)');
PREPARE lendora_reservation_fk FROM @lendora_reservation_fk_sql;
EXECUTE lendora_reservation_fk;
DEALLOCATE PREPARE lendora_reservation_fk;

SET @lendora_loan_fk_sql = IF(EXISTS (
    SELECT 1 FROM information_schema.key_column_usage
    WHERE table_schema = DATABASE() AND table_name = 'lendora_loan'
      AND column_name = 'reservation_id' AND referenced_table_schema = DATABASE()
      AND referenced_table_name = 'lendora_reservation' AND referenced_column_name = 'locate_id'
), 'DO 0', 'ALTER TABLE lendora_loan ADD CONSTRAINT fk_lendora_loan_reservation FOREIGN KEY (reservation_id) REFERENCES lendora_reservation (locate_id)');
PREPARE lendora_loan_fk FROM @lendora_loan_fk_sql;
EXECUTE lendora_loan_fk;
DEALLOCATE PREPARE lendora_loan_fk;
