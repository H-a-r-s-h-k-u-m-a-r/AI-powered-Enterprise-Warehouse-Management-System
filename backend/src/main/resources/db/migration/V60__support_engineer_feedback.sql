CREATE TABLE support.feedback (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id bigint NOT NULL,
    warehouse_id bigint NOT NULL,
    incident_id bigint,
    investigation_id bigint,
    article_code varchar(48),
    article_revision int,
    rating varchar(12) NOT NULL CHECK (rating IN ('HELPFUL','UNHELPFUL','INCORRECT')),
    note varchar(800) NOT NULL CHECK (length(btrim(note))>0),
    actor_id bigint NOT NULL REFERENCES iam.user_profile(id),
    correlation_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id,warehouse_id,incident_id,investigation_id)
        REFERENCES support.investigation(tenant_id,warehouse_id,incident_id,id),
    FOREIGN KEY (tenant_id,warehouse_id,article_code,article_revision)
        REFERENCES support.article(tenant_id,warehouse_id,code,revision),
    CHECK ((incident_id IS NULL)=(investigation_id IS NULL)),
    CHECK ((article_code IS NULL)=(article_revision IS NULL)),
    CHECK ((incident_id IS NULL)<>(article_code IS NULL))
);
CREATE INDEX support_feedback_run ON support.feedback(tenant_id,warehouse_id,investigation_id,id DESC);
CREATE INDEX support_feedback_article ON support.feedback(tenant_id,warehouse_id,article_code,article_revision,id DESC);
GRANT SELECT,INSERT ON support.feedback TO warehouse_runtime;
GRANT USAGE ON SEQUENCE support.feedback_id_seq TO warehouse_runtime;
