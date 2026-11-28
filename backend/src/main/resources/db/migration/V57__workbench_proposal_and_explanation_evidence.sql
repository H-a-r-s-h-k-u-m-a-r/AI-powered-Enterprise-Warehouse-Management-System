ALTER TABLE workbench.query_history DROP CONSTRAINT query_history_kind_check;
ALTER TABLE workbench.query_history ADD CONSTRAINT workbench_history_kind_check
    CHECK (kind IN ('PROPOSE','VALIDATE','EXECUTE','EXPORT','CANCEL','FEEDBACK','EXPLAIN'));
ALTER TABLE workbench.query_history ADD COLUMN proposal_sql varchar(4000);
ALTER TABLE workbench.query_history ADD CONSTRAINT workbench_proposal_sql_only
    CHECK (proposal_sql IS NULL OR kind='PROPOSE');
