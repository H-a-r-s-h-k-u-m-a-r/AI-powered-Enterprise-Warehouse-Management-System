ALTER FUNCTION ai.erase_conversation_content(bigint,bigint,bigint) SECURITY DEFINER;
REVOKE UPDATE (content,structured) ON ai.message FROM warehouse_runtime;
REVOKE UPDATE (evidence) ON ai.response_evidence FROM warehouse_runtime;
