-- MySQL 8 mysql-client initialization / explicit upgrade; do not use --force.
-- DDL is not transactionally atomic: errors stop this script and a corrected rerun is safe.
CREATE TABLE IF NOT EXISTS edi_x12_config (partner_code VARCHAR(64) PRIMARY KEY, auto_reply_997 BOOLEAN NOT NULL, require_997 BOOLEAN NOT NULL, ack_timeout_minutes INT NOT NULL);
CREATE TABLE IF NOT EXISTS edi_x12_ack_task (id VARCHAR(64) PRIMARY KEY, partner_code VARCHAR(64) NOT NULL, source_id VARCHAR(64) NOT NULL, auto_reply BOOLEAN NOT NULL, status VARCHAR(32) NOT NULL, detail LONGTEXT, updated_at BIGINT NOT NULL, lease_until BIGINT NOT NULL DEFAULT 0, owner VARCHAR(64), generation BIGINT NOT NULL DEFAULT 0);
CREATE TABLE IF NOT EXISTS edi_x12_ack_expected (id VARCHAR(64) PRIMARY KEY, partner_code VARCHAR(64) NOT NULL, event_id VARCHAR(64) NOT NULL, functional_id VARCHAR(8) NOT NULL, group_control VARCHAR(32) NOT NULL, usage_indicator VARCHAR(1) NOT NULL, status VARCHAR(32) NOT NULL, detail LONGTEXT, due_at BIGINT NOT NULL, updated_at BIGINT NOT NULL, transactions_json LONGTEXT);

DROP PROCEDURE IF EXISTS edi_initialize_x12_indexes;
DELIMITER $$
CREATE PROCEDURE edi_initialize_x12_indexes()
BEGIN
    DECLARE mismatched INT DEFAULT 0;
    DECLARE missing_column INT DEFAULT 0;
    DECLARE done INT DEFAULT 0;
    DECLARE table_value VARCHAR(64);
    DECLARE index_value VARCHAR(64);
    DECLARE columns_value VARCHAR(128);
    DECLARE index_cursor CURSOR FOR
        SELECT 'edi_x12_ack_task','idx_x12_ack_queue','status,updated_at'
        UNION ALL SELECT 'edi_x12_ack_expected','idx_x12_ack_expected_partner','partner_code,updated_at'
        UNION ALL SELECT 'edi_x12_ack_expected','idx_x12_ack_expected_match','partner_code,functional_id,group_control,status'
        UNION ALL SELECT 'edi_x12_ack_expected','idx_x12_ack_expected_event','event_id';
    DECLARE CONTINUE HANDLER FOR NOT FOUND SET done=1;

    -- Validate every existing named index BEFORE adding any missing index.
    SELECT COUNT(*) INTO mismatched FROM (
        SELECT table_name,index_name,MIN(non_unique) AS non_unique,
               GROUP_CONCAT(column_name ORDER BY seq_in_index SEPARATOR ',') AS column_list,
               SUM(sub_part IS NOT NULL) AS prefix_count
        FROM information_schema.statistics
        WHERE table_schema=DATABASE() AND (
            (table_name='edi_x12_ack_task' AND index_name='idx_x12_ack_queue') OR
            (table_name='edi_x12_ack_expected' AND index_name IN ('idx_x12_ack_expected_partner','idx_x12_ack_expected_match','idx_x12_ack_expected_event')))
        GROUP BY table_name,index_name
    ) existing_indexes
    WHERE non_unique<>1 OR prefix_count<>0 OR column_list<>CASE index_name
        WHEN 'idx_x12_ack_queue' THEN 'status,updated_at'
        WHEN 'idx_x12_ack_expected_partner' THEN 'partner_code,updated_at'
        WHEN 'idx_x12_ack_expected_match' THEN 'partner_code,functional_id,group_control,status'
        WHEN 'idx_x12_ack_expected_event' THEN 'event_id' END;
    IF mismatched<>0 THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='X12 index definition mismatch: inspect schema; existing indexes were not changed';
    END IF;

    SELECT COUNT(*) INTO missing_column FROM information_schema.columns
        WHERE table_schema=DATABASE() AND table_name='edi_x12_ack_expected' AND column_name='transactions_json';
    IF missing_column=0 THEN
        ALTER TABLE edi_x12_ack_expected ADD COLUMN transactions_json LONGTEXT;
    END IF;

    OPEN index_cursor;
    index_loop: LOOP
        FETCH index_cursor INTO table_value,index_value,columns_value;
        IF done=1 THEN LEAVE index_loop; END IF;
        IF NOT EXISTS (SELECT 1 FROM information_schema.statistics
                WHERE table_schema=DATABASE() AND table_name=table_value AND index_name=index_value) THEN
            SET @x12_index_ddl=CONCAT('CREATE INDEX ',index_value,' ON ',table_value,'(',columns_value,')');
            PREPARE x12_index_statement FROM @x12_index_ddl;
            EXECUTE x12_index_statement;
            DEALLOCATE PREPARE x12_index_statement;
        END IF;
    END LOOP;
    CLOSE index_cursor;
END$$
DELIMITER ;
CALL edi_initialize_x12_indexes();
DROP PROCEDURE edi_initialize_x12_indexes;
