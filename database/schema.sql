--
-- PostgreSQL database dump
--

\restrict 3XaQkYN9L8jAsZYREYyE5M5Nc7izYeG5dNxAwamRzBzI2OOJbYNBPBfnguXlfeV

-- Dumped from database version 16.16 (Ubuntu 16.16-0ubuntu0.24.04.1)
-- Dumped by pg_dump version 16.16 (Ubuntu 16.16-0ubuntu0.24.04.1)

SET statement_timeout = 0;
SET lock_timeout = 0;
SET idle_in_transaction_session_timeout = 0;
SET client_encoding = 'UTF8';
SET standard_conforming_strings = on;
SELECT pg_catalog.set_config('search_path', '', false);
SET check_function_bodies = false;
SET xmloption = content;
SET client_min_messages = warning;
SET row_security = off;

--
-- Name: directory; Type: SCHEMA; Schema: -; Owner: -
--

CREATE SCHEMA directory;


--
-- Name: public; Type: SCHEMA; Schema: -; Owner: -
--

-- *not* creating schema, since initdb creates it


--
-- Name: SCHEMA public; Type: COMMENT; Schema: -; Owner: -
--

COMMENT ON SCHEMA public IS '';


--
-- Name: audit_events_append_only(); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.audit_events_append_only() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
BEGIN
    RAISE EXCEPTION '稽核日誌為唯讀，不允許 %', TG_OP USING ERRCODE = '42501';
END
$$;


SET default_tablespace = '';

SET default_table_access_method = heap;

--
-- Name: departments; Type: TABLE; Schema: directory; Owner: -
--

CREATE TABLE directory.departments (
    code character varying(20) NOT NULL,
    name character varying(100) NOT NULL,
    active boolean DEFAULT true NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: employees; Type: TABLE; Schema: directory; Owner: -
--

CREATE TABLE directory.employees (
    emp_no character varying(20) NOT NULL,
    name character varying(100) NOT NULL,
    email character varying(254),
    dept_code character varying(20) NOT NULL,
    title character varying(100),
    manager_level smallint DEFAULT 0 NOT NULL,
    password_hash character varying(200) NOT NULL,
    active boolean DEFAULT true NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT employees_manager_level_check CHECK ((manager_level = ANY (ARRAY[0, 1, 2])))
);


--
-- Name: login_guard; Type: TABLE; Schema: directory; Owner: -
--

CREATE TABLE directory.login_guard (
    login_id character varying(50) NOT NULL,
    failed_count smallint DEFAULT 0 NOT NULL,
    last_failed_at timestamp with time zone,
    locked_until timestamp with time zone
);


--
-- Name: app_settings; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.app_settings (
    key character varying(60) NOT NULL,
    value character varying(500) NOT NULL,
    updated_by character varying(20) NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: attachments; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.attachments (
    id bigint NOT NULL,
    permit_id bigint NOT NULL,
    filename character varying(255) NOT NULL,
    content_type character varying(100) NOT NULL,
    size_bytes integer NOT NULL,
    sha256 character(64) NOT NULL,
    data bytea NOT NULL,
    uploaded_by character varying(20) NOT NULL,
    uploaded_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: attachments_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

ALTER TABLE public.attachments ALTER COLUMN id ADD GENERATED ALWAYS AS IDENTITY (
    SEQUENCE NAME public.attachments_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);


--
-- Name: audit_events; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.audit_events (
    id bigint NOT NULL,
    permit_id bigint,
    permit_no character varying(30),
    action character varying(30) NOT NULL,
    actor_emp_no character varying(20) NOT NULL,
    actor_name character varying(100) NOT NULL,
    actor_role character varying(20) NOT NULL,
    occurred_at timestamp with time zone NOT NULL,
    detail text DEFAULT '{}'::text NOT NULL,
    client_ip character varying(45),
    prev_hash character(64) NOT NULL,
    hash character(64) NOT NULL
);


--
-- Name: departments; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.departments (
    code character varying(20) NOT NULL,
    name character varying(100) NOT NULL,
    active boolean DEFAULT true NOT NULL,
    synced_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: drafts; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.drafts (
    id bigint NOT NULL,
    owner_emp_no character varying(20) NOT NULL,
    title character varying(100) NOT NULL,
    is_template boolean DEFAULT false NOT NULL,
    payload jsonb NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: COLUMN drafts.is_template; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.drafts.is_template IS 'true=常用範本，送出後保留可再次使用；false=一次性草稿，送出後刪除';


--
-- Name: drafts_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

ALTER TABLE public.drafts ALTER COLUMN id ADD GENERATED ALWAYS AS IDENTITY (
    SEQUENCE NAME public.drafts_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);


--
-- Name: flyway_schema_history; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.flyway_schema_history (
    installed_rank integer NOT NULL,
    version character varying(50),
    description character varying(200) NOT NULL,
    type character varying(20) NOT NULL,
    script character varying(1000) NOT NULL,
    checksum integer,
    installed_by character varying(100) NOT NULL,
    installed_on timestamp without time zone DEFAULT now() NOT NULL,
    execution_time integer NOT NULL,
    success boolean NOT NULL
);


--
-- Name: gate_inspections; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.gate_inspections (
    id bigint NOT NULL,
    permit_id bigint NOT NULL,
    permit_no character varying(30) NOT NULL,
    guard_emp_no character varying(20) NOT NULL,
    guard_name character varying(100) NOT NULL,
    method character varying(10) NOT NULL,
    result character varying(10) NOT NULL,
    reason character varying(500),
    item_summary character varying(300),
    inspected_at timestamp with time zone NOT NULL,
    CONSTRAINT gate_inspections_method_check CHECK (((method)::text = ANY ((ARRAY['SCAN'::character varying, 'MANUAL'::character varying])::text[]))),
    CONSTRAINT gate_inspections_result_check CHECK (((result)::text = ANY ((ARRAY['EXITED'::character varying, 'RETURNED'::character varying])::text[])))
);


--
-- Name: gate_inspections_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

ALTER TABLE public.gate_inspections ALTER COLUMN id ADD GENERATED ALWAYS AS IDENTITY (
    SEQUENCE NAME public.gate_inspections_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);


--
-- Name: job_runs; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.job_runs (
    job character varying(40) NOT NULL,
    period character varying(40) NOT NULL,
    started_at timestamp with time zone DEFAULT now() NOT NULL,
    finished_at timestamp with time zone,
    result character varying(500)
);


--
-- Name: TABLE job_runs; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON TABLE public.job_runs IS '排程去重：多台主機同時執行時，同一期別只會有一台真正執行';


--
-- Name: login_events; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.login_events (
    id bigint NOT NULL,
    login_id character varying(50) NOT NULL,
    success boolean NOT NULL,
    outcome character varying(30) NOT NULL,
    client_ip character varying(45),
    user_agent character varying(300),
    occurred_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: login_events_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

ALTER TABLE public.login_events ALTER COLUMN id ADD GENERATED ALWAYS AS IDENTITY (
    SEQUENCE NAME public.login_events_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);


--
-- Name: notifications; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.notifications (
    id bigint NOT NULL,
    type character varying(30) NOT NULL,
    recipient_emp_no character varying(20),
    recipient_name character varying(100),
    recipient_email character varying(254),
    subject character varying(200) NOT NULL,
    body text NOT NULL,
    status character varying(10) DEFAULT 'PENDING'::character varying NOT NULL,
    attempts smallint DEFAULT 0 NOT NULL,
    error character varying(500),
    ref character varying(100),
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    sent_at timestamp with time zone,
    next_attempt_at timestamp with time zone,
    CONSTRAINT notifications_status_check CHECK (((status)::text = ANY ((ARRAY['PENDING'::character varying, 'SENT'::character varying, 'FAILED'::character varying, 'SKIPPED'::character varying])::text[])))
);


--
-- Name: notifications_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

ALTER TABLE public.notifications ALTER COLUMN id ADD GENERATED ALWAYS AS IDENTITY (
    SEQUENCE NAME public.notifications_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);


--
-- Name: permit_items; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.permit_items (
    id bigint NOT NULL,
    permit_id bigint NOT NULL,
    line_no smallint NOT NULL,
    name character varying(100) NOT NULL,
    spec character varying(200),
    quantity numeric(12,3) NOT NULL,
    unit character varying(20) NOT NULL,
    remark character varying(200),
    CONSTRAINT permit_items_quantity_check CHECK ((quantity > (0)::numeric))
);


--
-- Name: permit_items_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

ALTER TABLE public.permit_items ALTER COLUMN id ADD GENERATED ALWAYS AS IDENTITY (
    SEQUENCE NAME public.permit_items_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);


--
-- Name: permit_sequences; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.permit_sequences (
    prefix character varying(10) NOT NULL,
    seq_date date NOT NULL,
    last_value integer NOT NULL
);


--
-- Name: permits; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.permits (
    id bigint NOT NULL,
    permit_no character varying(30) NOT NULL,
    source character varying(10) DEFAULT 'ONLINE'::character varying NOT NULL,
    status character varying(12) NOT NULL,
    applicant_emp_no character varying(20) NOT NULL,
    applicant_name character varying(100) NOT NULL,
    dept_code character varying(20) NOT NULL,
    dept_name character varying(100) NOT NULL,
    apply_date date NOT NULL,
    expected_exit_date date NOT NULL,
    recipient_type character varying(20) NOT NULL,
    recipient_name character varying(100) NOT NULL,
    recipient_phone character varying(30),
    purpose character varying(100),
    remark character varying(500),
    approver_emp_no character varying(20) NOT NULL,
    approver_name character varying(100) NOT NULL,
    approver_level smallint NOT NULL,
    revision integer DEFAULT 1 NOT NULL,
    submitted_at timestamp with time zone NOT NULL,
    approved_at timestamp with time zone,
    expires_at timestamp with time zone,
    exited_at timestamp with time zone,
    exited_by_emp_no character varying(20),
    exited_by_name character varying(100),
    returned_at timestamp with time zone,
    returned_by_role character varying(10),
    return_reason character varying(500),
    cancelled_at timestamp with time zone,
    cancel_reason character varying(500),
    paper_serial character varying(50),
    paper_exit_date date,
    late_reason character varying(500),
    search_text text DEFAULT ''::text NOT NULL,
    version integer DEFAULT 0 NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT ck_permits_approved CHECK ((((status)::text <> 'APPROVED'::text) OR ((approved_at IS NOT NULL) AND (expires_at IS NOT NULL)))),
    CONSTRAINT ck_permits_exited CHECK ((((status)::text <> 'EXITED'::text) OR (exited_at IS NOT NULL))),
    CONSTRAINT ck_permits_paper CHECK ((((source)::text = 'PAPER'::text) = (paper_serial IS NOT NULL))),
    CONSTRAINT permits_approver_level_check CHECK ((approver_level = ANY (ARRAY[1, 2]))),
    CONSTRAINT permits_recipient_type_check CHECK (((recipient_type)::text = ANY ((ARRAY['VENDOR'::character varying, 'CUSTOMER'::character varying, 'EMPLOYEE'::character varying, 'OTHER'::character varying])::text[]))),
    CONSTRAINT permits_returned_by_role_check CHECK (((returned_by_role)::text = ANY ((ARRAY['MANAGER'::character varying, 'GUARD'::character varying])::text[]))),
    CONSTRAINT permits_source_check CHECK (((source)::text = ANY ((ARRAY['ONLINE'::character varying, 'PAPER'::character varying])::text[]))),
    CONSTRAINT permits_status_check CHECK (((status)::text = ANY ((ARRAY['PENDING'::character varying, 'APPROVED'::character varying, 'RETURNED'::character varying, 'EXITED'::character varying, 'CANCELLED'::character varying, 'EXPIRED'::character varying])::text[])))
);


--
-- Name: COLUMN permits.revision; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.permits.revision IS '送審次數；退回後重新送審 +1';


--
-- Name: COLUMN permits.expires_at; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.permits.expires_at IS '核准後有效期限（FR-08 三日曆天），逾此時間未出廠即失效';


--
-- Name: COLUMN permits.version; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.permits.version IS '樂觀鎖版本；每次異動 +1，防止用舊畫面覆蓋新資料';


--
-- Name: permits_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

ALTER TABLE public.permits ALTER COLUMN id ADD GENERATED ALWAYS AS IDENTITY (
    SEQUENCE NAME public.permits_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);


--
-- Name: spring_session; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.spring_session (
    primary_id character(36) NOT NULL,
    session_id character(36) NOT NULL,
    creation_time bigint NOT NULL,
    last_access_time bigint NOT NULL,
    max_inactive_interval integer NOT NULL,
    expiry_time bigint NOT NULL,
    principal_name character varying(100)
);


--
-- Name: spring_session_attributes; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.spring_session_attributes (
    session_primary_id character(36) NOT NULL,
    attribute_name character varying(200) NOT NULL,
    attribute_bytes bytea NOT NULL
);


--
-- Name: user_roles; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.user_roles (
    emp_no character varying(20) NOT NULL,
    role character varying(20) NOT NULL,
    granted_by character varying(20) NOT NULL,
    granted_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT user_roles_role_check CHECK (((role)::text = ANY ((ARRAY['GUARD'::character varying, 'GA'::character varying, 'ADMIN'::character varying])::text[])))
);


--
-- Name: TABLE user_roles; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON TABLE public.user_roles IS '應用層角色：GUARD=警衛 GA=總務 ADMIN=系統管理員；經辦與主管身分由 ERP 資料推導';


--
-- Name: users; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.users (
    emp_no character varying(20) NOT NULL,
    name character varying(100) NOT NULL,
    email character varying(254),
    dept_code character varying(20),
    title character varying(100),
    manager_level smallint DEFAULT 0 NOT NULL,
    active boolean DEFAULT true NOT NULL,
    can_paper_backfill boolean DEFAULT false NOT NULL,
    last_login_at timestamp with time zone,
    synced_at timestamp with time zone DEFAULT now() NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT users_manager_level_check CHECK ((manager_level = ANY (ARRAY[0, 1, 2])))
);


--
-- Name: COLUMN users.manager_level; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.users.manager_level IS '0=一般員工 1=一級主管 2=二級主管（來源：ERP）';


--
-- Name: COLUMN users.can_paper_backfill; Type: COMMENT; Schema: public; Owner: -
--

COMMENT ON COLUMN public.users.can_paper_backfill IS '紙本補登個別授權（FR-10）';


--
-- Name: departments departments_pkey; Type: CONSTRAINT; Schema: directory; Owner: -
--

ALTER TABLE ONLY directory.departments
    ADD CONSTRAINT departments_pkey PRIMARY KEY (code);


--
-- Name: employees employees_pkey; Type: CONSTRAINT; Schema: directory; Owner: -
--

ALTER TABLE ONLY directory.employees
    ADD CONSTRAINT employees_pkey PRIMARY KEY (emp_no);


--
-- Name: login_guard login_guard_pkey; Type: CONSTRAINT; Schema: directory; Owner: -
--

ALTER TABLE ONLY directory.login_guard
    ADD CONSTRAINT login_guard_pkey PRIMARY KEY (login_id);


--
-- Name: app_settings app_settings_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.app_settings
    ADD CONSTRAINT app_settings_pkey PRIMARY KEY (key);


--
-- Name: attachments attachments_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.attachments
    ADD CONSTRAINT attachments_pkey PRIMARY KEY (id);


--
-- Name: audit_events audit_events_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.audit_events
    ADD CONSTRAINT audit_events_pkey PRIMARY KEY (id);


--
-- Name: departments departments_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.departments
    ADD CONSTRAINT departments_pkey PRIMARY KEY (code);


--
-- Name: drafts drafts_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.drafts
    ADD CONSTRAINT drafts_pkey PRIMARY KEY (id);


--
-- Name: flyway_schema_history flyway_schema_history_pk; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.flyway_schema_history
    ADD CONSTRAINT flyway_schema_history_pk PRIMARY KEY (installed_rank);


--
-- Name: gate_inspections gate_inspections_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.gate_inspections
    ADD CONSTRAINT gate_inspections_pkey PRIMARY KEY (id);


--
-- Name: job_runs job_runs_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.job_runs
    ADD CONSTRAINT job_runs_pkey PRIMARY KEY (job, period);


--
-- Name: login_events login_events_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.login_events
    ADD CONSTRAINT login_events_pkey PRIMARY KEY (id);


--
-- Name: notifications notifications_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.notifications
    ADD CONSTRAINT notifications_pkey PRIMARY KEY (id);


--
-- Name: permit_items permit_items_permit_id_line_no_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.permit_items
    ADD CONSTRAINT permit_items_permit_id_line_no_key UNIQUE (permit_id, line_no);


--
-- Name: permit_items permit_items_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.permit_items
    ADD CONSTRAINT permit_items_pkey PRIMARY KEY (id);


--
-- Name: permit_sequences permit_sequences_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.permit_sequences
    ADD CONSTRAINT permit_sequences_pkey PRIMARY KEY (prefix, seq_date);


--
-- Name: permits permits_permit_no_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.permits
    ADD CONSTRAINT permits_permit_no_key UNIQUE (permit_no);


--
-- Name: permits permits_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.permits
    ADD CONSTRAINT permits_pkey PRIMARY KEY (id);


--
-- Name: spring_session_attributes spring_session_attributes_pk; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.spring_session_attributes
    ADD CONSTRAINT spring_session_attributes_pk PRIMARY KEY (session_primary_id, attribute_name);


--
-- Name: spring_session spring_session_pk; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.spring_session
    ADD CONSTRAINT spring_session_pk PRIMARY KEY (primary_id);


--
-- Name: user_roles user_roles_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_roles
    ADD CONSTRAINT user_roles_pkey PRIMARY KEY (emp_no, role);


--
-- Name: users users_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.users
    ADD CONSTRAINT users_pkey PRIMARY KEY (emp_no);


--
-- Name: flyway_schema_history_s_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX flyway_schema_history_s_idx ON public.flyway_schema_history USING btree (success);


--
-- Name: ix_attachments_permit; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_attachments_permit ON public.attachments USING btree (permit_id);


--
-- Name: ix_audit_actor; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_audit_actor ON public.audit_events USING btree (actor_emp_no, occurred_at);


--
-- Name: ix_audit_permit; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_audit_permit ON public.audit_events USING btree (permit_id, id);


--
-- Name: ix_audit_permit_no; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_audit_permit_no ON public.audit_events USING btree (permit_no text_pattern_ops) WHERE (permit_no IS NOT NULL);


--
-- Name: ix_audit_time; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_audit_time ON public.audit_events USING btree (occurred_at);


--
-- Name: ix_drafts_owner; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_drafts_owner ON public.drafts USING btree (owner_emp_no, updated_at DESC);


--
-- Name: ix_gate_inspections_time; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_gate_inspections_time ON public.gate_inspections USING btree (inspected_at DESC, id DESC);


--
-- Name: ix_login_events_time; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_login_events_time ON public.login_events USING btree (occurred_at DESC);


--
-- Name: ix_notifications_status; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_notifications_status ON public.notifications USING btree (status, created_at);


--
-- Name: ix_permits_applicant; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_permits_applicant ON public.permits USING btree (applicant_emp_no, submitted_at DESC);


--
-- Name: ix_permits_apply_date; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_permits_apply_date ON public.permits USING btree (apply_date);


--
-- Name: ix_permits_approved_at; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_permits_approved_at ON public.permits USING btree (approved_at) WHERE (approved_at IS NOT NULL);


--
-- Name: ix_permits_approver; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_permits_approver ON public.permits USING btree (approver_emp_no, status);


--
-- Name: ix_permits_dept; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_permits_dept ON public.permits USING btree (dept_code, submitted_at DESC);


--
-- Name: ix_permits_exited_at; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_permits_exited_at ON public.permits USING btree (exited_at);


--
-- Name: ix_permits_expected_exit; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_permits_expected_exit ON public.permits USING btree (expected_exit_date);


--
-- Name: ix_permits_paper_exit; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_permits_paper_exit ON public.permits USING btree (paper_exit_date) WHERE ((source)::text = 'PAPER'::text);


--
-- Name: ix_permits_status_expiry; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_permits_status_expiry ON public.permits USING btree (status, expires_at);


--
-- Name: ix_permits_submitted; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_permits_submitted ON public.permits USING btree (submitted_at DESC, id DESC);


--
-- Name: ix_users_dept; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX ix_users_dept ON public.users USING btree (dept_code);


--
-- Name: spring_session_ix1; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX spring_session_ix1 ON public.spring_session USING btree (session_id);


--
-- Name: spring_session_ix2; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX spring_session_ix2 ON public.spring_session USING btree (expiry_time);


--
-- Name: spring_session_ix3; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX spring_session_ix3 ON public.spring_session USING btree (principal_name);


--
-- Name: ux_permits_paper_serial; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX ux_permits_paper_serial ON public.permits USING btree (paper_serial) WHERE (((source)::text = 'PAPER'::text) AND ((status)::text <> 'CANCELLED'::text));


--
-- Name: audit_events trg_audit_events_no_change; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER trg_audit_events_no_change BEFORE DELETE OR UPDATE ON public.audit_events FOR EACH ROW EXECUTE FUNCTION public.audit_events_append_only();


--
-- Name: audit_events trg_audit_events_no_truncate; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER trg_audit_events_no_truncate BEFORE TRUNCATE ON public.audit_events FOR EACH STATEMENT EXECUTE FUNCTION public.audit_events_append_only();


--
-- Name: employees employees_dept_code_fkey; Type: FK CONSTRAINT; Schema: directory; Owner: -
--

ALTER TABLE ONLY directory.employees
    ADD CONSTRAINT employees_dept_code_fkey FOREIGN KEY (dept_code) REFERENCES directory.departments(code);


--
-- Name: attachments attachments_permit_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.attachments
    ADD CONSTRAINT attachments_permit_id_fkey FOREIGN KEY (permit_id) REFERENCES public.permits(id) ON DELETE CASCADE;


--
-- Name: audit_events audit_events_permit_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.audit_events
    ADD CONSTRAINT audit_events_permit_id_fkey FOREIGN KEY (permit_id) REFERENCES public.permits(id);


--
-- Name: drafts drafts_owner_emp_no_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.drafts
    ADD CONSTRAINT drafts_owner_emp_no_fkey FOREIGN KEY (owner_emp_no) REFERENCES public.users(emp_no);


--
-- Name: gate_inspections gate_inspections_permit_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.gate_inspections
    ADD CONSTRAINT gate_inspections_permit_id_fkey FOREIGN KEY (permit_id) REFERENCES public.permits(id);


--
-- Name: permit_items permit_items_permit_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.permit_items
    ADD CONSTRAINT permit_items_permit_id_fkey FOREIGN KEY (permit_id) REFERENCES public.permits(id) ON DELETE CASCADE;


--
-- Name: permits permits_applicant_emp_no_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.permits
    ADD CONSTRAINT permits_applicant_emp_no_fkey FOREIGN KEY (applicant_emp_no) REFERENCES public.users(emp_no);


--
-- Name: permits permits_approver_emp_no_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.permits
    ADD CONSTRAINT permits_approver_emp_no_fkey FOREIGN KEY (approver_emp_no) REFERENCES public.users(emp_no);


--
-- Name: spring_session_attributes spring_session_attributes_fk; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.spring_session_attributes
    ADD CONSTRAINT spring_session_attributes_fk FOREIGN KEY (session_primary_id) REFERENCES public.spring_session(primary_id) ON DELETE CASCADE;


--
-- Name: user_roles user_roles_emp_no_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_roles
    ADD CONSTRAINT user_roles_emp_no_fkey FOREIGN KEY (emp_no) REFERENCES public.users(emp_no);


--
-- Name: users users_dept_code_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.users
    ADD CONSTRAINT users_dept_code_fkey FOREIGN KEY (dept_code) REFERENCES public.departments(code);


--
-- PostgreSQL database dump complete
--

\unrestrict 3XaQkYN9L8jAsZYREYyE5M5Nc7izYeG5dNxAwamRzBzI2OOJbYNBPBfnguXlfeV

