-- Batches are immutable. Only the worker advances the per-recipient state.
CREATE TABLE notice_sender (
    kind text PRIMARY KEY CHECK(kind IN ('service','team')),
    uid uuid NOT NULL UNIQUE REFERENCES users(id) ON DELETE CASCADE
);

CREATE TABLE notice_batch (
    id uuid PRIMARY KEY,
    actor uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    kind text NOT NULL CHECK(kind IN ('team','service')),
    content text NOT NULL CHECK(char_length(content) BETWEEN 1 AND 4000),
    everyone boolean NOT NULL,
    email_copy boolean NOT NULL,
    selection text NOT NULL,
    total integer NOT NULL DEFAULT 0,
    created_at timestamptz NOT NULL DEFAULT now(),
    stopped boolean NOT NULL DEFAULT false,
    finished_at timestamptz
);
CREATE INDEX notice_owner_history ON notice_batch(actor,created_at DESC);
CREATE INDEX notice_work ON notice_batch(created_at) WHERE finished_at IS NULL;

CREATE TABLE notice_delivery (
    batch uuid NOT NULL REFERENCES notice_batch(id) ON DELETE CASCADE,
    uid uuid NOT NULL,
    state text NOT NULL DEFAULT 'pending' CHECK(state IN ('pending','saved','skipped')),
    notification_id uuid,
    mail_to text,
    mail_state text NOT NULL DEFAULT 'none' CHECK(mail_state IN ('none','waiting','sending','sent','skipped','failed')),
    attempts int NOT NULL DEFAULT 0,
    retry_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY(batch,uid)
);
CREATE INDEX notice_next ON notice_delivery(batch,uid) WHERE state='pending';
CREATE INDEX notice_mail ON notice_delivery(retry_at) WHERE mail_state IN ('waiting','sending');
CREATE INDEX notice_message ON notifications(message_id,user_id) WHERE message_id IS NOT NULL;
CREATE INDEX notice_inbox ON notifications(user_id,created_at DESC,id DESC);

CREATE TABLE notice_preference (
    uid uuid PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    chats boolean NOT NULL DEFAULT true,
    tasks boolean NOT NULL DEFAULT true,
    service boolean NOT NULL DEFAULT true,
    team boolean NOT NULL DEFAULT true,
    quiet boolean NOT NULL DEFAULT false,
    from_minute int NOT NULL DEFAULT 1320 CHECK(from_minute BETWEEN 0 AND 1439),
    to_minute int NOT NULL DEFAULT 480 CHECK(to_minute BETWEEN 0 AND 1439),
    zone text NOT NULL DEFAULT 'UTC'
);

-- Only the server creates official identities. They must never acquire a session or staff grant.
CREATE FUNCTION notice_identity_guard() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE who uuid;
BEGIN
    IF TG_TABLE_NAME='users' THEN who:=OLD.id; ELSE who:=NEW.user_id; END IF;
    IF EXISTS(SELECT FROM notice_sender WHERE uid=who) THEN
        RAISE EXCEPTION 'protected notification identity' USING ERRCODE='23514';
    END IF;
    IF TG_OP='DELETE' THEN RETURN OLD; END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER notice_lock_user BEFORE UPDATE OR DELETE ON users FOR EACH ROW EXECUTE FUNCTION notice_identity_guard();
CREATE TRIGGER notice_lock_session BEFORE INSERT OR UPDATE OF user_id ON sessions FOR EACH ROW EXECUTE FUNCTION notice_identity_guard();
CREATE TRIGGER notice_lock_role BEFORE INSERT OR UPDATE ON service_admins FOR EACH ROW EXECUTE FUNCTION notice_identity_guard();
CREATE TRIGGER notice_lock_block BEFORE INSERT OR UPDATE ON user_blocks FOR EACH ROW EXECUTE FUNCTION notice_identity_guard();

CREATE FUNCTION notice_push_allowed(person uuid, category text) RETURNS boolean LANGUAGE sql STABLE AS $$
    SELECT COALESCE((SELECT
        CASE category WHEN 'service' THEN service WHEN 'team' THEN team WHEN 'tasks' THEN tasks ELSE chats END
        AND (NOT quiet OR CASE WHEN from_minute < to_minute
          THEN minute < from_minute OR minute >= to_minute
          ELSE minute >= to_minute AND minute < from_minute END)
        FROM notice_preference p CROSS JOIN LATERAL (
          SELECT floor(extract(epoch FROM (now() AT TIME ZONE p.zone)::time)/60)::int AS minute
        ) t WHERE uid=person), true)
$$;
CREATE FUNCTION notice_chat_kind(chat uuid) RETURNS text LANGUAGE sql STABLE AS $$
    SELECT COALESCE((SELECT s.kind FROM conversation_members m JOIN notice_sender s ON s.uid=m.user_id
        JOIN conversations c ON m.conversation_id=c.id WHERE c.id=chat AND c.type='DIRECT' LIMIT 1),'chats')
$$;

-- Web Push uses a payload-free wakeup, never a message preview. Bind it to an active login.
CREATE TABLE notice_vapid (
    singleton boolean PRIMARY KEY DEFAULT true CHECK(singleton),
    public_key text NOT NULL,
    private_key bytea NOT NULL
);
CREATE TABLE notice_subscription (
    id uuid PRIMARY KEY,
    session_id uuid NOT NULL UNIQUE REFERENCES sessions(id) ON DELETE CASCADE,
    endpoint text NOT NULL UNIQUE CHECK(length(endpoint)<=2048),
    created_at timestamptz NOT NULL DEFAULT now()
);
-- Follow one refresh chain only. A new login never inherits another session's subscription.
CREATE FUNCTION notice_refresh_binding() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE notice_subscription b SET session_id=NEW.id FROM sessions s
    WHERE b.session_id=NEW.previous_session_id AND s.id=b.session_id
      AND s.user_id=NEW.user_id AND s.device_id IS NOT DISTINCT FROM NEW.device_id;
    RETURN NEW;
END $$;
CREATE TRIGGER notice_refresh AFTER INSERT ON sessions FOR EACH ROW
    WHEN (NEW.previous_session_id IS NOT NULL) EXECUTE FUNCTION notice_refresh_binding();
CREATE TABLE notice_wakeup (
    subscription uuid PRIMARY KEY REFERENCES notice_subscription(id) ON DELETE CASCADE,
    notification_id uuid NOT NULL REFERENCES notifications(id) ON DELETE CASCADE,
    due timestamptz NOT NULL DEFAULT now(),
    attempts int NOT NULL DEFAULT 0
);
CREATE FUNCTION notice_queue_push() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO notice_wakeup(subscription,notification_id)
    SELECT b.id, NEW.id FROM notice_subscription b JOIN sessions s ON b.session_id=s.id
    WHERE s.user_id=NEW.user_id AND s.expires_at>now() AND s.revoked_at IS NULL
      AND (NEW.conversation_id IS NULL OR EXISTS(SELECT FROM conversation_members m
          WHERE m.conversation_id=NEW.conversation_id AND m.user_id=NEW.user_id AND m.left_at IS NULL
            AND (m.muted_until IS NULL OR m.muted_until<=now())))
      AND notice_push_allowed(NEW.user_id, COALESCE(NEW.payload->>'kind','chats'))
    ON CONFLICT(subscription) DO UPDATE SET notification_id=EXCLUDED.notification_id, due=now(), attempts=0;
    RETURN NEW;
END $$;
CREATE TRIGGER notice_wake AFTER INSERT ON notifications FOR EACH ROW EXECUTE FUNCTION notice_queue_push();

-- Use the durable per-user event stream, including events created while the user is offline.
-- Message text is resolved with a fresh membership check when the inbox is opened.
CREATE FUNCTION notice_from_event() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE mid uuid; category text;
BEGIN
    IF NOT EXISTS(SELECT FROM notice_sender WHERE uid=NEW.user_id) THEN
        IF NEW.event_type='MESSAGE_CREATED' AND NEW.payload#>>'{message,type}' <> 'SYSTEM'
          AND NEW.payload#>>'{message,senderId}' <> NEW.user_id::text
          AND EXISTS(SELECT FROM conversation_members WHERE user_id=NEW.user_id AND conversation_id=NEW.scope_id
            AND left_at IS NULL AND (muted_until IS NULL OR muted_until<=now() OR notice_chat_kind(NEW.scope_id) IN ('service','team'))) THEN
            SELECT m.id, COALESCE(s.kind,'chats') INTO mid, category
            FROM messages m LEFT JOIN notice_sender s ON s.uid=m.sender_id
            WHERE m.conversation_id=NEW.scope_id AND m.id=(NEW.payload#>>'{message,id}')::uuid;
            IF FOUND THEN
                INSERT INTO notifications(id,user_id,type,conversation_id,message_id,payload)
                VALUES(gen_random_uuid(),NEW.user_id,'NEW_MESSAGE',NEW.scope_id,mid,jsonb_build_object('kind',category));
            END IF;
        ELSIF NEW.scope='TASK' AND NEW.event_type IN ('TASK_CREATED','TASK_UPDATED','TASK_COMMENT_ADDED')
          AND EXISTS(SELECT FROM tasks WHERE id=NEW.scope_id AND deleted_at IS NULL)
          AND COALESCE(NEW.payload#>>'{comment,authorId}',NEW.payload#>>'{task,createdBy}','')<>NEW.user_id::text THEN
            INSERT INTO notifications(id,user_id,type,task_id,payload)
            VALUES(gen_random_uuid(),NEW.user_id,CASE NEW.event_type WHEN 'TASK_COMMENT_ADDED' THEN 'TASK_COMMENT'
                WHEN 'TASK_CREATED' THEN 'TASK_ASSIGNED' ELSE 'TASK_UPDATED' END,
                NEW.scope_id,'{"kind":"tasks"}'::jsonb);
        END IF;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER notice_events AFTER INSERT ON sync_events FOR EACH ROW
    WHEN (NEW.event_type IN ('MESSAGE_CREATED','TASK_CREATED','TASK_UPDATED','TASK_COMMENT_ADDED'))
    EXECUTE FUNCTION notice_from_event();
