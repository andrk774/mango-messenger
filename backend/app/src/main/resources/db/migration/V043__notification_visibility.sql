-- Keep task delivery, inbox reads and the last check before Web Push consistent
-- with TaskRepository.VISIBLE_TO, including membership revoked since delivery.
CREATE FUNCTION notice_task_visible(person uuid, target uuid) RETURNS boolean
LANGUAGE sql STABLE AS $$
    SELECT EXISTS (
        SELECT FROM tasks t WHERE t.id=target AND t.deleted_at IS NULL AND (
            t.created_by=person
            OR EXISTS (SELECT FROM task_assignees a WHERE a.task_id=t.id
                AND a.user_id=person AND (a.removed_at IS NULL OR a.assigned_at>a.removed_at))
            OR EXISTS (SELECT FROM conversation_members cm WHERE cm.conversation_id=t.conversation_id
                AND cm.user_id=person AND cm.left_at IS NULL)
        )
    )
$$;

CREATE OR REPLACE FUNCTION notice_from_event() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE mid uuid; category text; actor uuid;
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
        ELSIF NEW.scope='TASK' AND NEW.event_type IN ('TASK_CREATED','TASK_UPDATED','TASK_COMMENT_ADDED') THEN
            -- A task snapshot contains its creator, who need not be the editor.
            -- Only consider changes written by this transaction. A no-op assignment
            -- also emits a sync snapshot but has no corresponding history entry.
            SELECT actor_id INTO actor FROM task_events
             WHERE task_id=NEW.scope_id AND xmin=pg_current_xact_id()::xid
             ORDER BY id DESC LIMIT 1;
            IF actor <> NEW.user_id AND notice_task_visible(NEW.user_id,NEW.scope_id) THEN
                INSERT INTO notifications(id,user_id,type,task_id,payload)
                VALUES(gen_random_uuid(),NEW.user_id,CASE NEW.event_type WHEN 'TASK_COMMENT_ADDED' THEN 'TASK_COMMENT'
                    WHEN 'TASK_CREATED' THEN 'TASK_ASSIGNED' ELSE 'TASK_UPDATED' END,
                    NEW.scope_id,'{"kind":"tasks"}'::jsonb);
            END IF;
        END IF;
    END IF;
    RETURN NEW;
END $$;
