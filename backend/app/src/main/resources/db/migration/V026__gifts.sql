-- Gifts use existing Mango points. No money, cryptocurrency or external custody.
CREATE TABLE gift_designs (
 id uuid PRIMARY KEY, creator_id uuid REFERENCES users(id) ON DELETE CASCADE,
 name text NOT NULL CHECK(length(name) BETWEEN 1 AND 80), art text NOT NULL,
 image bytea, price bigint NOT NULL CHECK(price BETWEEN 1 AND 1000000),
 collectible boolean NOT NULL DEFAULT false, supply integer CHECK(supply > 0),
 minted integer NOT NULL DEFAULT 0 CHECK(minted >= 0), enabled boolean NOT NULL DEFAULT true,
 created_at timestamptz NOT NULL DEFAULT now(), CHECK(supply IS NULL OR minted <= supply)
);
CREATE TABLE gifts (
 id uuid PRIMARY KEY, design_id uuid NOT NULL REFERENCES gift_designs(id),
 serial integer NOT NULL CHECK(serial > 0), owner_id uuid NOT NULL REFERENCES users(id),
 sender_id uuid NOT NULL REFERENCES users(id), recipient_id uuid NOT NULL REFERENCES users(id),
 note text NOT NULL DEFAULT '' CHECK(length(note)<=300), anonymous boolean NOT NULL DEFAULT false,
 displayed boolean NOT NULL DEFAULT false, created_at timestamptz NOT NULL DEFAULT now(),
 UNIQUE(design_id,serial)
);
CREATE INDEX gifts_owner ON gifts(owner_id,created_at DESC,id);
CREATE TABLE gift_listings (
 gift_id uuid PRIMARY KEY REFERENCES gifts(id) ON DELETE CASCADE,
 id uuid UNIQUE NOT NULL, seller_id uuid NOT NULL REFERENCES users(id),
 price bigint NOT NULL CHECK(price BETWEEN 1 AND 1000000), created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE gift_operations (
 actor_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE, id uuid NOT NULL,
 request text NOT NULL, result text NOT NULL, created_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(actor_id,id)
);
CREATE TABLE gift_history (
 id bigserial PRIMARY KEY, gift_id uuid NOT NULL REFERENCES gifts(id) ON DELETE CASCADE,
 kind text NOT NULL CHECK(kind IN ('SEND','TRANSFER','BUY')),
 from_id uuid NOT NULL REFERENCES users(id), to_id uuid NOT NULL REFERENCES users(id),
 price bigint NOT NULL CHECK(price>=0), created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX gift_history_gift ON gift_history(gift_id,id);
CREATE TABLE gift_ai_drafts (
 id uuid PRIMARY KEY, creator_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
 name text NOT NULL, prompt text NOT NULL, status text NOT NULL CHECK(status IN ('PENDING','READY','FAILED')),
 created_at timestamptz NOT NULL DEFAULT now()
);
INSERT INTO gift_designs(id,name,art,price,collectible,supply) VALUES
 ('00000000-0000-4000-8000-000000000001','Сочное манго','mango',10,false,NULL),
 ('00000000-0000-4000-8000-000000000002','От всего сердца','heart',25,false,NULL),
 ('00000000-0000-4000-8000-000000000003','Счастливая звезда','star',100,true,1000),
 ('00000000-0000-4000-8000-000000000004','К новым высотам','rocket',250,true,500);
