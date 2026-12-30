-- =====================================================================
-- 出廠放行單電子化作業系統  核心資料結構（PostgreSQL 16）
-- 對應需求規格書 第 7 章「主要資料物件」：
--   放行單主檔、貨品明細、草稿、簽核紀錄（稽核日誌）、警衛查驗紀錄、
--   紙本補登附件、操作稽核日誌、通知紀錄
-- =====================================================================

-- ---------- 組織與使用者（由 ERP 同步，本系統只加上應用層角色） ----------
CREATE TABLE departments (
    code       varchar(20)  PRIMARY KEY,
    name       varchar(100) NOT NULL,
    active     boolean      NOT NULL DEFAULT true,
    synced_at  timestamptz  NOT NULL DEFAULT now()
);

CREATE TABLE users (
    emp_no             varchar(20)  PRIMARY KEY,
    name               varchar(100) NOT NULL,
    email              varchar(254),
    dept_code          varchar(20)  REFERENCES departments (code),
    title              varchar(100),
    manager_level      smallint     NOT NULL DEFAULT 0 CHECK (manager_level IN (0, 1, 2)),
    active             boolean      NOT NULL DEFAULT true,
    can_paper_backfill boolean      NOT NULL DEFAULT false,
    last_login_at      timestamptz,
    synced_at          timestamptz  NOT NULL DEFAULT now(),
    created_at         timestamptz  NOT NULL DEFAULT now()
);
CREATE INDEX ix_users_dept ON users (dept_code);
COMMENT ON COLUMN users.manager_level IS '0=一般員工 1=一級主管 2=二級主管（來源：ERP）';
COMMENT ON COLUMN users.can_paper_backfill IS '紙本補登個別授權（FR-10）';

CREATE TABLE user_roles (
    emp_no     varchar(20) NOT NULL REFERENCES users (emp_no),
    role       varchar(20) NOT NULL CHECK (role IN ('GUARD', 'GA', 'ADMIN')),
    granted_by varchar(20) NOT NULL,
    granted_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (emp_no, role)
);
COMMENT ON TABLE user_roles IS '應用層角色：GUARD=警衛 GA=總務 ADMIN=系統管理員；經辦與主管身分由 ERP 資料推導';

-- ---------- 草稿（FR-01）----------
CREATE TABLE drafts (
    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    owner_emp_no varchar(20)  NOT NULL REFERENCES users (emp_no),
    title        varchar(100) NOT NULL,
    is_template  boolean      NOT NULL DEFAULT false,
    payload      jsonb        NOT NULL,
    created_at   timestamptz  NOT NULL DEFAULT now(),
    updated_at   timestamptz  NOT NULL DEFAULT now()
);
CREATE INDEX ix_drafts_owner ON drafts (owner_emp_no, updated_at DESC);
COMMENT ON COLUMN drafts.is_template IS 'true=常用範本，送出後保留可再次使用；false=一次性草稿，送出後刪除';

-- ---------- 單號（FR-02）：每日流水號，與放行單同一交易配號，交易失敗不會跳號 ----------
CREATE TABLE permit_sequences (
    prefix     varchar(10) NOT NULL,
    seq_date   date        NOT NULL,
    last_value integer     NOT NULL,
    PRIMARY KEY (prefix, seq_date)
);

-- ---------- 放行單主檔 ----------
CREATE TABLE permits (
    id                 bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    permit_no          varchar(30)  NOT NULL UNIQUE,
    source             varchar(10)  NOT NULL DEFAULT 'ONLINE' CHECK (source IN ('ONLINE', 'PAPER')),
    status             varchar(12)  NOT NULL
        CHECK (status IN ('PENDING', 'APPROVED', 'RETURNED', 'EXITED', 'CANCELLED', 'EXPIRED')),
    applicant_emp_no   varchar(20)  NOT NULL REFERENCES users (emp_no),
    applicant_name     varchar(100) NOT NULL,
    dept_code          varchar(20)  NOT NULL,
    dept_name          varchar(100) NOT NULL,
    apply_date         date         NOT NULL,
    expected_exit_date date         NOT NULL,
    recipient_type     varchar(20)  NOT NULL CHECK (recipient_type IN ('VENDOR', 'CUSTOMER', 'EMPLOYEE', 'OTHER')),
    recipient_name     varchar(100) NOT NULL,
    recipient_phone    varchar(30),
    purpose            varchar(100),
    remark             varchar(500),
    approver_emp_no    varchar(20)  NOT NULL REFERENCES users (emp_no),
    approver_name      varchar(100) NOT NULL,
    approver_level     smallint     NOT NULL CHECK (approver_level IN (1, 2)),
    revision           integer      NOT NULL DEFAULT 1,
    submitted_at       timestamptz  NOT NULL,
    approved_at        timestamptz,
    expires_at         timestamptz,
    exited_at          timestamptz,
    exited_by_emp_no   varchar(20),
    exited_by_name     varchar(100),
    returned_at        timestamptz,
    returned_by_role   varchar(10) CHECK (returned_by_role IN ('MANAGER', 'GUARD')),
    return_reason      varchar(500),
    cancelled_at       timestamptz,
    cancel_reason      varchar(500),
    paper_serial       varchar(50),
    paper_exit_date    date,
    late_reason        varchar(500),
    search_text        text         NOT NULL DEFAULT '',
    version            integer      NOT NULL DEFAULT 0,
    created_at         timestamptz  NOT NULL DEFAULT now(),
    updated_at         timestamptz  NOT NULL DEFAULT now(),
    CONSTRAINT ck_permits_paper CHECK ((source = 'PAPER') = (paper_serial IS NOT NULL)),
    CONSTRAINT ck_permits_approved CHECK (status <> 'APPROVED' OR (approved_at IS NOT NULL AND expires_at IS NOT NULL)),
    CONSTRAINT ck_permits_exited CHECK (status <> 'EXITED' OR exited_at IS NOT NULL)
);
CREATE INDEX ix_permits_applicant ON permits (applicant_emp_no, submitted_at DESC);
CREATE INDEX ix_permits_dept ON permits (dept_code, submitted_at DESC);
CREATE INDEX ix_permits_approver ON permits (approver_emp_no, status);
CREATE INDEX ix_permits_status_expiry ON permits (status, expires_at);
CREATE INDEX ix_permits_apply_date ON permits (apply_date);
CREATE INDEX ix_permits_exited_at ON permits (exited_at);
-- 同一張紙本單只能有一筆有效補登；撤回後可重新補登
CREATE UNIQUE INDEX ux_permits_paper_serial ON permits (paper_serial) WHERE source = 'PAPER' AND status <> 'CANCELLED';
COMMENT ON COLUMN permits.version IS '樂觀鎖版本；每次異動 +1，防止用舊畫面覆蓋新資料';
COMMENT ON COLUMN permits.revision IS '送審次數；退回後重新送審 +1';
COMMENT ON COLUMN permits.expires_at IS '核准後有效期限（FR-08 三日曆天），逾此時間未出廠即失效';

CREATE TABLE permit_items (
    id        bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    permit_id bigint         NOT NULL REFERENCES permits (id) ON DELETE CASCADE,
    line_no   smallint       NOT NULL,
    name      varchar(100)   NOT NULL,
    spec      varchar(200),
    quantity  numeric(12, 3) NOT NULL CHECK (quantity > 0),
    unit      varchar(20)    NOT NULL,
    remark    varchar(200),
    UNIQUE (permit_id, line_no)
);

-- ---------- 警衛查驗紀錄（FR-04、FR-06）----------
CREATE TABLE gate_inspections (
    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    permit_id    bigint       NOT NULL REFERENCES permits (id),
    permit_no    varchar(30)  NOT NULL,
    guard_emp_no varchar(20)  NOT NULL,
    guard_name   varchar(100) NOT NULL,
    method       varchar(10)  NOT NULL CHECK (method IN ('SCAN', 'MANUAL')),
    result       varchar(10)  NOT NULL CHECK (result IN ('EXITED', 'RETURNED')),
    reason       varchar(500),
    item_summary varchar(300),
    inspected_at timestamptz  NOT NULL
);
CREATE INDEX ix_gate_inspections_time ON gate_inspections (inspected_at DESC);

-- ---------- 紙本補登附件（FR-10）：存資料庫，備份與還原時與單據一致 ----------
CREATE TABLE attachments (
    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    permit_id    bigint       NOT NULL REFERENCES permits (id) ON DELETE CASCADE,
    filename     varchar(255) NOT NULL,
    content_type varchar(100) NOT NULL,
    size_bytes   integer      NOT NULL,
    sha256       char(64)     NOT NULL,
    data         bytea        NOT NULL,
    uploaded_by  varchar(20)  NOT NULL,
    uploaded_at  timestamptz  NOT NULL DEFAULT now()
);
CREATE INDEX ix_attachments_permit ON attachments (permit_id);

-- ---------- 稽核軌跡（FR-09）：只能新增；每筆以 HMAC 串接前一筆，竄改可被偵測 ----------
CREATE TABLE audit_events (
    id           bigint       PRIMARY KEY,
    permit_id    bigint       REFERENCES permits (id),
    permit_no    varchar(30),
    action       varchar(30)  NOT NULL,
    actor_emp_no varchar(20)  NOT NULL,
    actor_name   varchar(100) NOT NULL,
    actor_role   varchar(20)  NOT NULL,
    occurred_at  timestamptz  NOT NULL,
    detail       text         NOT NULL DEFAULT '{}',
    client_ip    varchar(45),
    prev_hash    char(64)     NOT NULL,
    hash         char(64)     NOT NULL
);
CREATE INDEX ix_audit_permit ON audit_events (permit_id, id);
CREATE INDEX ix_audit_time ON audit_events (occurred_at);
CREATE INDEX ix_audit_actor ON audit_events (actor_emp_no, occurred_at);

CREATE FUNCTION audit_events_append_only() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    RAISE EXCEPTION '稽核日誌為唯讀，不允許 %', TG_OP USING ERRCODE = '42501';
END
$$;

CREATE TRIGGER trg_audit_events_no_change
    BEFORE UPDATE OR DELETE ON audit_events
    FOR EACH ROW EXECUTE FUNCTION audit_events_append_only();

CREATE TRIGGER trg_audit_events_no_truncate
    BEFORE TRUNCATE ON audit_events
    FOR EACH STATEMENT EXECUTE FUNCTION audit_events_append_only();

-- ---------- 通知紀錄（FR-08）：先寫入再寄送（outbox），寄信失敗不影響簽核流程 ----------
CREATE TABLE notifications (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    type             varchar(30)  NOT NULL,
    recipient_emp_no varchar(20),
    recipient_name   varchar(100),
    recipient_email  varchar(254),
    subject          varchar(200) NOT NULL,
    body             text         NOT NULL,
    status           varchar(10)  NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'SENT', 'FAILED', 'SKIPPED')),
    attempts         smallint     NOT NULL DEFAULT 0,
    error            varchar(500),
    ref              varchar(100),
    created_at       timestamptz  NOT NULL DEFAULT now(),
    sent_at          timestamptz
);
CREATE INDEX ix_notifications_status ON notifications (status, created_at);

-- ---------- 登入紀錄 ----------
CREATE TABLE login_events (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    login_id    varchar(50) NOT NULL,
    success     boolean     NOT NULL,
    outcome     varchar(30) NOT NULL,
    client_ip   varchar(45),
    user_agent  varchar(300),
    occurred_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_login_events_time ON login_events (occurred_at DESC);

-- ---------- 系統設定與排程執行紀錄 ----------
CREATE TABLE app_settings (
    key        varchar(60)  PRIMARY KEY,
    value      varchar(500) NOT NULL,
    updated_by varchar(20)  NOT NULL,
    updated_at timestamptz  NOT NULL DEFAULT now()
);

CREATE TABLE job_runs (
    job         varchar(40) NOT NULL,
    period      varchar(40) NOT NULL,
    started_at  timestamptz NOT NULL DEFAULT now(),
    finished_at timestamptz,
    result      varchar(500),
    PRIMARY KEY (job, period)
);
COMMENT ON TABLE job_runs IS '排程去重：多台主機同時執行時，同一期別只會有一台真正執行';
