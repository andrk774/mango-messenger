-- A bounded history page is valid only for one committed legacy revision.
-- Counters change in the SAME transaction as messages, reactions and files.
CREATE TABLE e2ee_legacy_revisions (
    conversation_id uuid PRIMARY KEY REFERENCES conversations(id) ON DELETE CASCADE,
    revision bigint NOT NULL DEFAULT 1 CHECK (revision > 0)
);

CREATE FUNCTION e2ee_touch_legacy_revision() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE old_chat uuid; new_chat uuid; chat uuid;
BEGIN
    IF TG_TABLE_NAME = 'message_reactions' THEN
        IF TG_OP <> 'INSERT' THEN SELECT conversation_id INTO old_chat FROM messages WHERE id=OLD.message_id; END IF;
        IF TG_OP <> 'DELETE' THEN SELECT conversation_id INTO new_chat FROM messages WHERE id=NEW.message_id; END IF;
    ELSE
        IF TG_OP <> 'INSERT' THEN old_chat := OLD.conversation_id; END IF;
        IF TG_OP <> 'DELETE' THEN new_chat := NEW.conversation_id; END IF;
    END IF;
    FOR chat IN SELECT DISTINCT x FROM unnest(ARRAY[old_chat,new_chat]) x WHERE x IS NOT NULL ORDER BY x LOOP
        -- A cascading deletion of the conversation needs no new counter.
        INSERT INTO e2ee_legacy_revisions(conversation_id,revision)
        SELECT id,1 FROM conversations WHERE id=chat
        ON CONFLICT(conversation_id) DO UPDATE SET revision=e2ee_legacy_revisions.revision+1;
    END LOOP;
    RETURN NULL;
END;
$$;
CREATE TRIGGER e2ee_legacy_messages AFTER INSERT OR UPDATE OR DELETE ON messages
    FOR EACH ROW EXECUTE FUNCTION e2ee_touch_legacy_revision();
CREATE TRIGGER e2ee_legacy_reactions AFTER INSERT OR UPDATE OR DELETE ON message_reactions
    FOR EACH ROW EXECUTE FUNCTION e2ee_touch_legacy_revision();
CREATE TRIGGER e2ee_legacy_attachments AFTER INSERT OR UPDATE OR DELETE ON attachments
    FOR EACH ROW EXECUTE FUNCTION e2ee_touch_legacy_revision();
