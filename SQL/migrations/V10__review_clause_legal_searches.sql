ALTER TABLE agent_run
    DROP CHECK chk_ar_limits,
    ADD CONSTRAINT chk_ar_limits CHECK (
        model_rounds <= 8
        AND tool_calls <= 16
        AND structure_retries <= 1
        AND (mcp_search_count + web_search_count) <= CASE WHEN run_type = 'REVIEW' THEN 16 ELSE 2 END
        AND (mcp_fetch_count + web_fetch_count) <= 3
    );
