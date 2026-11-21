-- Explicit administrator migration ONLY. Not in the Docker auto-init directory.
-- Take a verified backup and stop queue writers first. Execute with mysql client.
DELIMITER $$
CREATE PROCEDURE migrate_outbound_environment(IN queue_type CHAR(3), IN business_key VARCHAR(32))
main: BEGIN
    DECLARE queue_table VARCHAR(64);
    DECLARE legacy_index VARCHAR(64);
    DECLARE existing_column INT;
    DECLARE new_index INT;
    DECLARE legacy_index_count INT;
    IF queue_type NOT IN ('855','856') OR business_key NOT IN ('order_id','asn_number') THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Unexpected migration target';
    END IF;
    SET queue_table=CONCAT('edi_order',queue_type,'_job');
    SELECT COUNT(*) INTO existing_column FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name=queue_table AND column_name='environment';
    SELECT COUNT(*) INTO new_index FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name=queue_table AND index_name=CONCAT('uq_order',queue_type,'_environment') AND non_unique=0;
    IF existing_column=1 AND new_index=3 THEN LEAVE main; END IF;
    IF existing_column<>0 OR new_index<>0 THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Partial migration: inspect metadata and recover before retrying';
    END IF;
    SET @check_sql=CONCAT('SELECT COUNT(*) INTO @invalid_envelopes FROM ',queue_table,' WHERE x12_body IS NULL OR BINARY LEFT(x12_body,3)<>''ISA'' OR CHAR_LENGTH(x12_body)<106 OR BINARY SUBSTRING(x12_body,103,1) NOT IN (''T'',''P'')');
    PREPARE check_stmt FROM @check_sql; EXECUTE check_stmt; DEALLOCATE PREPARE check_stmt;
    IF @invalid_envelopes<>0 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Invalid frozen envelopes: no DDL executed'; END IF;
    SET @check_sql=CONCAT('SELECT COUNT(*) INTO @duplicate_keys FROM (SELECT partner_code,SUBSTRING(x12_body,103,1),',business_key,' FROM ',queue_table,' GROUP BY partner_code,SUBSTRING(x12_body,103,1),',business_key,' HAVING COUNT(*)>1) duplicates');
    PREPARE check_stmt FROM @check_sql; EXECUTE check_stmt; DEALLOCATE PREPARE check_stmt;
    IF @duplicate_keys<>0 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Duplicate environment keys: no DDL executed'; END IF;
    SELECT MIN(index_name),COUNT(*) INTO legacy_index,legacy_index_count FROM (
        SELECT index_name,GROUP_CONCAT(column_name ORDER BY seq_in_index SEPARATOR ',') AS columns_list
        FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name=queue_table AND non_unique=0
        GROUP BY index_name
    ) indexes WHERE columns_list=CONCAT('partner_code,',business_key);
    IF legacy_index IS NULL OR legacy_index_count<>1 THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Legacy unique key missing: inspect schema before migration'; END IF;
    SET @ddl=CONCAT('ALTER TABLE ',queue_table,' ADD COLUMN environment CHAR(1) GENERATED ALWAYS AS (SUBSTRING(x12_body,103,1)) VIRTUAL, DROP INDEX `',REPLACE(legacy_index,'`','``'),'`, ADD CONSTRAINT uq_order',queue_type,'_environment UNIQUE(partner_code,environment,',business_key,')');
    PREPARE ddl_stmt FROM @ddl; EXECUTE ddl_stmt; DEALLOCATE PREPARE ddl_stmt;
END$$
DELIMITER ;
CALL migrate_outbound_environment('855','order_id');
CALL migrate_outbound_environment('856','asn_number');
DROP PROCEDURE migrate_outbound_environment;
