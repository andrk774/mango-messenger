-- Preferences belong to the member. Archiving never deletes or mutes messages.
ALTER TABLE conversation_members
    ADD COLUMN chat_folder varchar(40) NOT NULL DEFAULT '',
    ADD COLUMN is_archived boolean NOT NULL DEFAULT false;
