-- Independent of the read cursor. A reminder belongs to one membership.
ALTER TABLE conversation_members ADD COLUMN return_later boolean NOT NULL DEFAULT false;
