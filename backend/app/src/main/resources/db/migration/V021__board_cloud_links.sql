CREATE TABLE kanban_cloud_links (
 id uuid PRIMARY KEY,
 board_id uuid NOT NULL REFERENCES kanban_boards(id) ON DELETE CASCADE,
 task_id uuid NOT NULL REFERENCES tasks(id) ON DELETE CASCADE,
 title varchar(160) NOT NULL,
 url text NOT NULL,
 created_by uuid NOT NULL REFERENCES users(id),
 created_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(board_id, task_id, url)
);
