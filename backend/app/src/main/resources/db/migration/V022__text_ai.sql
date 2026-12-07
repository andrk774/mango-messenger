CREATE TABLE ai_text_settings(id integer PRIMARY KEY CHECK(id=1), cipher text NOT NULL);
CREATE TABLE ai_text_requests(
 user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
 request_id uuid NOT NULL,
 created_at timestamptz NOT NULL DEFAULT now(),
 reserved_microusd bigint NOT NULL CHECK(reserved_microusd>0),
 PRIMARY KEY(user_id,request_id)
);
CREATE INDEX ai_text_requests_created ON ai_text_requests(created_at);
