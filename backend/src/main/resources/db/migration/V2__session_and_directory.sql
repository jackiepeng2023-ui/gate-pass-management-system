-- =====================================================================
-- 1) 登入工作階段（Spring Session JDBC 標準結構）：存資料庫，重啟或多台主機時不會被登出
-- =====================================================================
CREATE TABLE SPRING_SESSION (
    PRIMARY_ID            CHAR(36) NOT NULL,
    SESSION_ID            CHAR(36) NOT NULL,
    CREATION_TIME         BIGINT   NOT NULL,
    LAST_ACCESS_TIME      BIGINT   NOT NULL,
    MAX_INACTIVE_INTERVAL INT      NOT NULL,
    EXPIRY_TIME           BIGINT   NOT NULL,
    PRINCIPAL_NAME        VARCHAR(100),
    CONSTRAINT SPRING_SESSION_PK PRIMARY KEY (PRIMARY_ID)
);
CREATE UNIQUE INDEX SPRING_SESSION_IX1 ON SPRING_SESSION (SESSION_ID);
CREATE INDEX SPRING_SESSION_IX2 ON SPRING_SESSION (EXPIRY_TIME);
CREATE INDEX SPRING_SESSION_IX3 ON SPRING_SESSION (PRINCIPAL_NAME);

CREATE TABLE SPRING_SESSION_ATTRIBUTES (
    SESSION_PRIMARY_ID CHAR(36)     NOT NULL,
    ATTRIBUTE_NAME     VARCHAR(200) NOT NULL,
    ATTRIBUTE_BYTES    BYTEA        NOT NULL,
    CONSTRAINT SPRING_SESSION_ATTRIBUTES_PK PRIMARY KEY (SESSION_PRIMARY_ID, ATTRIBUTE_NAME),
    CONSTRAINT SPRING_SESSION_ATTRIBUTES_FK FOREIGN KEY (SESSION_PRIMARY_ID)
        REFERENCES SPRING_SESSION (PRIMARY_ID) ON DELETE CASCADE
);

-- =====================================================================
-- 2) 內建員工目錄（獨立 schema）
--    用途一：尚未接上企業 ERP 時，作為帳號來源（ERP_MODE=builtin）
--    用途二：以 Web API 形式對外提供，作為 ERP 介接測試用的模擬器（/erp-sim/api/v1）
--    本系統主程式只透過 ErpClient 介面取用，不直接讀這個 schema。
-- =====================================================================
CREATE SCHEMA directory;

CREATE TABLE directory.departments (
    code       varchar(20)  PRIMARY KEY,
    name       varchar(100) NOT NULL,
    active     boolean      NOT NULL DEFAULT true,
    updated_at timestamptz  NOT NULL DEFAULT now()
);

CREATE TABLE directory.employees (
    emp_no        varchar(20)  PRIMARY KEY,
    name          varchar(100) NOT NULL,
    email         varchar(254),
    dept_code     varchar(20)  NOT NULL REFERENCES directory.departments (code),
    title         varchar(100),
    manager_level smallint     NOT NULL DEFAULT 0 CHECK (manager_level IN (0, 1, 2)),
    password_hash varchar(200) NOT NULL,
    active        boolean      NOT NULL DEFAULT true,
    updated_at    timestamptz  NOT NULL DEFAULT now()
);

-- 登入錯誤計數與鎖定（FR-12）：以「輸入的帳號」為鍵，帳號不存在也同樣計數，
-- 因此回應內容無法用來判斷帳號是否存在。
CREATE TABLE directory.login_guard (
    login_id       varchar(50) PRIMARY KEY,
    failed_count   smallint    NOT NULL DEFAULT 0,
    last_failed_at timestamptz,
    locked_until   timestamptz
);
