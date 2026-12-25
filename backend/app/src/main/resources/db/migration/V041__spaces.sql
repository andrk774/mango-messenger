-- Small private servers. Media streams are peer-to-peer and never enter PostgreSQL.
CREATE TABLE hub_spaces (
 id bigserial PRIMARY KEY, title text NOT NULL CHECK(length(title) BETWEEN 1 AND 64),
 owner_uid uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
 invite uuid NOT NULL DEFAULT gen_random_uuid() UNIQUE,
 expires timestamptz NOT NULL DEFAULT now()+interval '7 days',
 keywords text NOT NULL DEFAULT '', no_links boolean NOT NULL DEFAULT false,
 intro text NOT NULL DEFAULT '', bot text NOT NULL DEFAULT 'Маяк',
 command text NOT NULL DEFAULT 'rules', reply text NOT NULL DEFAULT 'Берегите друг друга и уважайте собеседников.',
 created timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE hub_roles (
 sid bigint NOT NULL REFERENCES hub_spaces ON DELETE CASCADE, title text NOT NULL,
 post boolean NOT NULL DEFAULT true, speak boolean NOT NULL DEFAULT true, share boolean NOT NULL DEFAULT true,
 moderate boolean NOT NULL DEFAULT false, PRIMARY KEY(sid,title)
);
CREATE TABLE hub_people (
 sid bigint NOT NULL, uid uuid NOT NULL REFERENCES users ON DELETE CASCADE,
 badge text NOT NULL DEFAULT 'Участник', topics jsonb NOT NULL DEFAULT '[]',
 ready boolean NOT NULL DEFAULT false, muted_until timestamptz,
 PRIMARY KEY(sid,uid), FOREIGN KEY(sid,badge) REFERENCES hub_roles(sid,title)
);
CREATE INDEX hub_people_uid ON hub_people(uid);
CREATE TABLE hub_excluded(sid bigint REFERENCES hub_spaces ON DELETE CASCADE,uid uuid REFERENCES users ON DELETE CASCADE, PRIMARY KEY(sid,uid));
CREATE TABLE hub_channels (
 id bigserial PRIMARY KEY, sid bigint NOT NULL REFERENCES hub_spaces ON DELETE CASCADE,
 title text NOT NULL CHECK(length(title) BETWEEN 1 AND 46), category text NOT NULL CHECK(length(category) BETWEEN 1 AND 42),
 kind text NOT NULL CHECK(kind IN ('chat','forum','voice')), archived boolean NOT NULL DEFAULT false,
 UNIQUE(sid,id), UNIQUE(sid,category,title)
);
CREATE TABLE hub_posts (
 id bigserial PRIMARY KEY, ch bigint NOT NULL REFERENCES hub_channels ON DELETE CASCADE, uid uuid REFERENCES users ON DELETE SET NULL,
 title text NOT NULL DEFAULT '', tag text NOT NULL DEFAULT '', parent bigint, bot text,
 body text NOT NULL CHECK(length(body) BETWEEN 1 AND 2500), pinned boolean NOT NULL DEFAULT false,
 solved bigint, hidden boolean NOT NULL DEFAULT false, created timestamptz NOT NULL DEFAULT now(),
 nonce uuid NOT NULL DEFAULT gen_random_uuid(), UNIQUE(uid,nonce), UNIQUE(ch,id),
 FOREIGN KEY(ch,parent) REFERENCES hub_posts(ch,id) ON DELETE CASCADE
);
CREATE INDEX hub_posts_page ON hub_posts(ch,parent,id DESC);
CREATE INDEX hub_posts_rate ON hub_posts(uid,created);
CREATE TABLE hub_votes (
 post_id bigint REFERENCES hub_posts ON DELETE CASCADE, uid uuid REFERENCES users ON DELETE CASCADE, yes boolean NOT NULL, PRIMARY KEY(post_id,uid)
);
CREATE TABLE hub_requests (
 sender uuid REFERENCES users ON DELETE CASCADE, receiver uuid REFERENCES users ON DELETE CASCADE,
 note text NOT NULL CHECK(length(note) BETWEEN 1 AND 320), state text NOT NULL CHECK(state IN ('pending','accepted','ignored')),
 created timestamptz NOT NULL DEFAULT now(), PRIMARY KEY(sender,receiver), CHECK(sender<>receiver)
);
CREATE INDEX hub_inbox ON hub_requests(receiver,state,created);
CREATE TABLE hub_preferences(uid uuid PRIMARY KEY REFERENCES users ON DELETE CASCADE, approval boolean NOT NULL);
CREATE UNLOGGED TABLE hub_voice (
 peer uuid PRIMARY KEY DEFAULT gen_random_uuid(), uid uuid UNIQUE NOT NULL, sid bigint NOT NULL, ch bigint NOT NULL,
 seen timestamptz NOT NULL DEFAULT now(), mic boolean NOT NULL DEFAULT false, screen boolean NOT NULL DEFAULT false,
 FOREIGN KEY(sid,uid) REFERENCES hub_people ON DELETE CASCADE,
 FOREIGN KEY(sid,ch) REFERENCES hub_channels(sid,id) ON DELETE CASCADE
);
CREATE INDEX hub_voice_room ON hub_voice(ch,seen);
CREATE UNLOGGED TABLE hub_signals (
 id bigserial PRIMARY KEY, src uuid NOT NULL REFERENCES hub_voice(peer) ON DELETE CASCADE,
 dst uuid NOT NULL REFERENCES hub_voice(peer) ON DELETE CASCADE, packet jsonb NOT NULL,
 created timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX hub_signal_dest ON hub_signals(dst,id);
CREATE INDEX hub_signal_ttl ON hub_signals(created);
CREATE INDEX hub_voice_ttl ON hub_voice(seen);
CREATE VIEW hub_profiles WITH (security_invoker=true) AS
 SELECT id AS uid,username::text AS handle FROM users WHERE deleted_at IS NULL AND email_verified AND NOT EXISTS(SELECT 1 FROM user_blocks b WHERE b.user_id=users.id);
CREATE FUNCTION hub_contact(a uuid,b uuid) RETURNS boolean LANGUAGE sql STABLE AS $$
 SELECT EXISTS(SELECT 1 FROM hub_profiles WHERE uid=b)
$$;
CREATE FUNCTION hub_dm_allowed(a uuid,b uuid) RETURNS boolean
LANGUAGE sql STABLE AS $$
 SELECT NOT EXISTS (SELECT 1 FROM hub_preferences WHERE uid=b AND approval)
   OR EXISTS (SELECT 1 FROM hub_requests WHERE state='accepted' AND ((sender=a AND receiver=b) OR (sender=b AND receiver=a)))
   OR EXISTS(SELECT 1 FROM conversations WHERE type='DIRECT' AND deleted_at IS NULL AND
     direct_key=least(a::text,b::text)||':'||greatest(a::text,b::text))
$$;
CREATE FUNCTION hub_run(actor uuid,p jsonb) RETURNS jsonb
LANGUAGE plpgsql AS $hub$
DECLARE
 op text := p->>'op'; sid0 bigint:=coalesce((p->>'sid')::bigint,0); cid bigint:=coalesce((p->>'ch')::bigint,0);
 tid bigint:=nullif((p->>'thread')::bigint,0); mid bigint:=(p->>'mid')::bigint;
 who uuid; actor_name text; nm text:=btrim(p->>'name'); msg text:=btrim(p->>'text'); cat text:=btrim(p->>'category');
 s hub_spaces; c hub_channels; author hub_people; role0 hub_roles; own boolean; mod0 boolean;
 targ hub_people; post0 hub_posts; voice0 hub_voice; other hub_voice;
 val jsonb; resp jsonb; mine boolean; tag0 text; bid text; cmd text; at0 timestamptz := clock_timestamp();
BEGIN
 SELECT handle INTO actor_name FROM hub_profiles WHERE uid=actor;
 IF NOT FOUND THEN RAISE EXCEPTION 'Войдите в аккаунт' USING ERRCODE='P7001'; END IF;
 IF op='home' THEN
  -- Sweep abandoned, unlogged signaling records even if the next visitor only reads the inbox.
  DELETE FROM hub_voice WHERE seen<now()-interval '20 seconds';
  RETURN jsonb_build_object('me',actor_name,
   'approval',coalesce((SELECT approval FROM hub_preferences WHERE uid=actor),false),
   'spaces',coalesce((SELECT jsonb_agg(jsonb_build_object('id',x.id,'title',x.title,'owner',x.owner_uid=actor) ORDER BY x.id DESC)
      FROM hub_spaces x JOIN hub_people y ON x.id=y.sid WHERE y.uid=actor),'[]'),
   'inbox',coalesce((SELECT jsonb_agg(t) FROM (SELECT u.handle AS name,r.note,r.created FROM hub_requests r JOIN hub_profiles u ON u.uid=r.sender
     WHERE r.receiver=actor AND r.state='pending' AND hub_contact(r.sender,actor) ORDER BY r.created DESC LIMIT 100)t),'[]'),
   'outbox',coalesce((SELECT jsonb_agg(t) FROM (SELECT u.handle AS name,case when r.state='accepted' then 'accepted' else 'sent' end AS status
    FROM hub_requests r JOIN hub_profiles u ON u.uid=r.receiver WHERE sender=actor ORDER BY r.created DESC LIMIT 30)t),'[]'));
 END IF;
 IF op='approval' THEN
  INSERT INTO hub_preferences VALUES(actor,(p->>'enabled')::boolean) ON CONFLICT(uid) DO UPDATE SET approval=excluded.approval;
  RETURN '{}';
 END IF;
 IF op IN ('request','answer','assign','kick','mute','unban') THEN
  SELECT uid INTO who FROM hub_profiles WHERE lower(handle)=lower(ltrim(nm,'@'));
  IF who IS NULL OR actor=who THEN RAISE EXCEPTION 'Пользователь недоступен' USING ERRCODE='P7001'; END IF;
 END IF;
 IF op='request' THEN
  PERFORM pg_advisory_xact_lock(hashtextextended('intro:'||actor,0));
  IF coalesce(length(msg),0) NOT BETWEEN 1 AND 320 OR NOT hub_contact(actor,who) THEN RAISE EXCEPTION 'Запрос недоступен' USING ERRCODE='P7001'; END IF;
  IF (SELECT count(*) FROM hub_requests WHERE sender=actor AND created>now()-interval '1 day')>=10 THEN
    RAISE EXCEPTION 'Лимит в 10 запросов за сутки' USING ERRCODE='P7001'; END IF;
  INSERT INTO hub_requests(sender,receiver,note,state) VALUES(actor,who,msg,'pending') ON CONFLICT DO NOTHING;
  RETURN '{}';
 ELSIF op='answer' THEN
  UPDATE hub_requests SET state=CASE WHEN (p->>'yes')::boolean THEN 'accepted' ELSE 'ignored' END
    WHERE sender=who AND receiver=actor AND state='pending' AND hub_contact(who,actor);
  IF NOT FOUND THEN RAISE EXCEPTION 'Запрос уже обработан' USING ERRCODE='P7001'; END IF;
  RETURN '{}';
 END IF;
 IF op='create' OR op='join' THEN
  PERFORM pg_advisory_xact_lock(hashtextextended('spaces:'||actor,0));
  IF (SELECT count(*) FROM hub_people WHERE uid=actor)>=50 THEN RAISE EXCEPTION 'Достигнут предел серверов' USING ERRCODE='P7001'; END IF;
  IF op='create' THEN
   IF coalesce(length(nm),0) NOT BETWEEN 1 AND 64 THEN RAISE EXCEPTION 'Укажите название сервера' USING ERRCODE='P7001'; END IF;
   INSERT INTO hub_spaces(title,owner_uid) VALUES(nm,actor) RETURNING id INTO sid0;
   INSERT INTO hub_roles(sid,title,post,speak,share,moderate) VALUES (sid0,'Участник',true,true,true,false),(sid0,'Модератор',true,true,true,true),(sid0,'Читатель',false,false,false,false);
   INSERT INTO hub_channels(sid,title,category,kind) VALUES(sid0,'Общий','Общение','chat'),(sid0,'Вопросы','Обсуждения','forum'),(sid0,'Гостиная','Голосовые','voice');
  ELSE
   SELECT id INTO sid0 FROM hub_spaces WHERE invite=(p->>'code')::uuid AND expires>now() FOR UPDATE;
   IF NOT FOUND OR EXISTS(SELECT 1 FROM hub_excluded WHERE sid=sid0 AND uid=actor) THEN RAISE EXCEPTION 'Приглашение недействительно' USING ERRCODE='P7001'; END IF;
   IF (SELECT count(*) FROM hub_people WHERE sid=sid0)>=300 THEN RAISE EXCEPTION 'Сервер заполнен' USING ERRCODE='P7001'; END IF;
  END IF;
  INSERT INTO hub_people(sid,uid,ready) VALUES(sid0,actor,op='create') ON CONFLICT DO NOTHING;
  RETURN jsonb_build_object('sid',sid0);
 END IF;
 SELECT * INTO s FROM hub_spaces WHERE id=sid0;
 SELECT * INTO author FROM hub_people WHERE sid=sid0 AND uid=actor;
 IF NOT FOUND THEN RAISE EXCEPTION 'Нет доступа к серверу' USING ERRCODE='P7001'; END IF;
 SELECT * INTO role0 FROM hub_roles WHERE sid=sid0 AND title=author.badge;
 own:=s.owner_uid=actor; mod0:=own OR role0.moderate;
 IF op='leave' THEN
   IF own THEN RAISE EXCEPTION 'Владелец не может покинуть сервер' USING ERRCODE='P7001'; END IF;
   DELETE FROM hub_people WHERE sid=sid0 AND uid=actor; RETURN '{}';
 END IF;
 IF op='interests' THEN
  UPDATE hub_people SET ready=true, topics=coalesce((SELECT jsonb_agg(DISTINCT category) FROM hub_channels WHERE sid=sid0 AND NOT archived AND (p->'topics') ? category),'[]') WHERE sid=sid0 AND uid=actor;
  RETURN '{}';
 END IF;
 IF op IN ('rotate','channel','role','assign','rules','unban','archive') THEN
   IF NOT own THEN RAISE EXCEPTION 'Требуются права владельца' USING ERRCODE='P7001'; END IF;
   PERFORM 1 FROM hub_spaces WHERE id=sid0 FOR UPDATE;
   CASE op
    WHEN 'rotate' THEN UPDATE hub_spaces SET invite=gen_random_uuid(),expires=now()+interval '7 days' WHERE id=sid0;
    WHEN 'channel' THEN
     IF coalesce(length(nm),0) NOT BETWEEN 1 AND 46 OR coalesce(length(cat),0) NOT BETWEEN 1 AND 42 OR (SELECT count(*) FROM hub_channels WHERE sid=sid0 AND NOT archived)>=50 THEN RAISE EXCEPTION 'Проверьте название, категорию и лимит каналов' USING ERRCODE='P7001'; END IF;
     INSERT INTO hub_channels(sid,title,category,kind) VALUES(sid0,nm,cat,p->>'kind') RETURNING id INTO cid;
     RETURN jsonb_build_object('ch',cid);
    WHEN 'archive' THEN
     IF (SELECT count(*) FROM hub_channels WHERE sid=sid0 AND NOT archived)<2 THEN RAISE EXCEPTION 'Оставьте хотя бы один канал' USING ERRCODE='P7001'; END IF;
     UPDATE hub_channels SET archived=true WHERE sid=sid0 AND id=cid;
     DELETE FROM hub_voice WHERE sid=sid0 AND ch=cid;
    WHEN 'role' THEN
     IF coalesce(length(nm),0) NOT BETWEEN 1 AND 30 OR nm IN ('Владелец','Участник','Модератор','Читатель') THEN RAISE EXCEPTION 'Выберите своё название для роли' USING ERRCODE='P7001'; END IF;
     IF NOT EXISTS(SELECT 1 FROM hub_roles WHERE sid=sid0 AND title=nm) AND
         (SELECT count(*) FROM hub_roles WHERE sid=sid0)>=50 THEN RAISE EXCEPTION 'Достигнут предел ролей' USING ERRCODE='P7001'; END IF;
     INSERT INTO hub_roles VALUES(sid0,nm,(p->>'post')::boolean,(p->>'speak')::boolean,(p->>'share')::boolean,(p->>'moderate')::boolean)
      ON CONFLICT(sid,title) DO UPDATE SET post=excluded.post,speak=excluded.speak,share=excluded.share,moderate=excluded.moderate;
     DELETE FROM hub_voice v USING hub_people m WHERE m.sid=sid0 AND v.sid=sid0 AND m.uid=v.uid AND m.badge=nm;
    WHEN 'assign' THEN
     UPDATE hub_people SET badge=p->>'badge' WHERE uid=who AND sid=sid0;
     IF NOT FOUND THEN RAISE EXCEPTION 'Участник не найден' USING ERRCODE='P7001'; END IF;
     DELETE FROM hub_voice WHERE uid=who AND sid=sid0;
    WHEN 'unban' THEN DELETE FROM hub_excluded WHERE uid=who AND sid=sid0;
    WHEN 'rules' THEN
     IF coalesce(p->>'command','') !~ '^[a-z][a-z0-9_]{0,15}$' OR p->>'command' IN ('poll','roll','help','who') OR coalesce(length(trim(p->>'bot')),0) NOT BETWEEN 1 AND 24 THEN RAISE EXCEPTION 'Проверьте имя бота и команду латиницей' USING ERRCODE='P7001'; END IF;
     UPDATE hub_spaces SET keywords=left(lower(coalesce(p->>'keywords','')),500),no_links=(p->>'links')::boolean,
     intro=left(coalesce(p->>'intro',''),400),bot=trim(p->>'bot'),command=p->>'command',reply=left(coalesce(nullif(trim(p->>'reply'),''),'Правила пока не заданы.'),800) WHERE id=sid0;
   END CASE;
   RETURN '{}';
 END IF;
 IF op IN ('kick','mute') THEN
  SELECT * INTO targ FROM hub_people WHERE sid=sid0 AND uid=who FOR UPDATE;
  IF NOT FOUND OR NOT mod0 OR who=s.owner_uid OR (NOT own AND (SELECT moderate FROM hub_roles WHERE sid=sid0 AND title=targ.badge)) THEN
    RAISE EXCEPTION 'Недостаточно прав' USING ERRCODE='P7001'; END IF;
  IF op='kick' THEN
    INSERT INTO hub_excluded VALUES(sid0,who) ON CONFLICT DO NOTHING;
    DELETE FROM hub_people WHERE uid=who AND sid=sid0;
  ELSE
    UPDATE hub_people SET muted_until=CASE WHEN (p->>'enabled')::boolean THEN now()+interval '10 minutes' END WHERE uid=who AND sid=sid0;
    DELETE FROM hub_voice WHERE uid=who AND sid=sid0;
  END IF;
  RETURN '{}';
 END IF;
 IF op='state' THEN
  resp:=jsonb_build_object('id',sid0,'owner',own,'moderate',mod0,'title',s.title,'intro',s.intro,
    'speak',role0.speak,'share',role0.share,'canPost',role0.post,'muted',coalesce(author.muted_until>now(),false),
    'badge',author.badge,'ready',author.ready,'topics',author.topics,'bot',s.bot,'command',s.command,
    'channels',(SELECT jsonb_agg(jsonb_build_object('id',x.id,'name',x.title,'group',x.category,'kind',x.kind,
     'live',coalesce((SELECT jsonb_agg(u.handle ORDER BY u.handle) FROM hub_voice v JOIN hub_profiles u ON u.uid=v.uid
     WHERE v.ch=x.id AND v.seen>now()-interval '18 seconds'),'[]')) ORDER BY x.id) FROM hub_channels x WHERE x.sid=sid0 AND NOT x.archived),
    'members',(SELECT jsonb_agg(jsonb_build_object('name',u.handle,'badge',m.badge,'owner',m.uid=s.owner_uid,
     'muted',coalesce(m.muted_until>now(),false)) ORDER BY m.uid=s.owner_uid DESC,u.handle)
     FROM hub_people m JOIN hub_profiles u ON u.uid=m.uid WHERE m.sid=sid0));
  IF own THEN
    resp:=resp||jsonb_build_object('invite',s.invite,'expires',s.expires,'keywords',s.keywords,'links',s.no_links,'reply',s.reply,
      'roles',(SELECT jsonb_agg(x ORDER BY x.title) FROM hub_roles x WHERE sid=sid0),
      'banned',coalesce((SELECT jsonb_agg(u.handle) FROM hub_excluded b JOIN hub_profiles u ON u.uid=b.uid WHERE b.sid=sid0),'[]'));
  END IF;
  RETURN resp;
 END IF;
 SELECT * INTO c FROM hub_channels WHERE id=cid AND sid=sid0 AND NOT archived;
 IF NOT FOUND THEN RAISE EXCEPTION 'Канал недоступен' USING ERRCODE='P7001'; END IF;
 IF op IN ('connect','pulse','signal','disconnect') THEN
  IF c.kind<>'voice' THEN RAISE EXCEPTION 'Выберите голосовую комнату' USING ERRCODE='P7001'; END IF;
  IF op='disconnect' THEN
    DELETE FROM hub_voice WHERE uid=actor AND peer=(p->>'peer')::uuid AND ch=cid;
    RETURN '{}';
  END IF;
  IF author.muted_until>now() OR NOT role0.speak THEN RAISE EXCEPTION 'Доступ к голосу ограничен' USING ERRCODE='P7001'; END IF;
  IF op='connect' THEN
   PERFORM 1 FROM hub_channels WHERE id=cid AND NOT archived FOR UPDATE;
   IF NOT FOUND THEN RAISE EXCEPTION 'Комната закрыта' USING ERRCODE='P7001'; END IF;
   DELETE FROM hub_voice WHERE uid=actor OR seen<now()-interval '20 seconds';
   IF (SELECT count(*) FROM hub_voice WHERE ch=cid)>=6 THEN RAISE EXCEPTION 'В комнате уже шесть участников' USING ERRCODE='P7001'; END IF;
   INSERT INTO hub_voice(uid,sid,ch) VALUES(actor,sid0,cid) RETURNING * INTO voice0;
  ELSE
   SELECT * INTO voice0 FROM hub_voice WHERE uid=actor AND peer=(p->>'peer')::uuid AND ch=cid AND seen>now()-interval '20 seconds';
   IF NOT FOUND THEN RAISE EXCEPTION 'Подключитесь к комнате заново' USING ERRCODE='P7001'; END IF;
  END IF;
  IF op='signal' THEN
   SELECT * INTO other FROM hub_voice WHERE ch=cid AND uid<>actor AND peer=(p->>'to')::uuid AND seen>now()-interval '20 seconds';
   IF NOT FOUND THEN RETURN '{}'; END IF;
   val:=p->'packet';
   IF length(val::text)>44000 OR coalesce(val->>'type','') NOT IN ('offer','answer','ice') OR
      (val->>'type'<>'ice' AND (jsonb_typeof(val->'sdp') IS DISTINCT FROM 'string' OR
      (NOT role0.share AND (val->>'sdp') ~ '(^|[\r\n])m=video[^\r\n]*[\r\n]+([^m][^\r\n]*[\r\n]+)*a=send'))) THEN
     RAISE EXCEPTION 'Неверные параметры связи' USING ERRCODE='P7001'; END IF;
   IF (SELECT count(*) FROM hub_signals WHERE dst=other.peer)>=160 THEN RAISE EXCEPTION 'Повторите подключение' USING ERRCODE='P7001'; END IF;
   INSERT INTO hub_signals(src,dst,packet) VALUES(voice0.peer,other.peer,val);
   RETURN '{}';
  END IF;
  IF (p->>'screen')::boolean AND NOT role0.share THEN RAISE EXCEPTION 'Демонстрация запрещена' USING ERRCODE='P7001'; END IF;
  UPDATE hub_voice SET seen=now(),mic=coalesce((p->>'mic')::boolean,false),screen=coalesce((p->>'screen')::boolean,false) WHERE peer=voice0.peer;
  DELETE FROM hub_signals WHERE (dst=voice0.peer AND id<=coalesce((p->>'ack')::bigint,0)) OR created<now()-interval '35 seconds';
  RETURN jsonb_build_object('peer',voice0.peer,
   'peers',(SELECT jsonb_agg(jsonb_build_object('peer',v.peer,'name',u.handle,'mic',v.mic,'screen',v.screen,'share',r.share) ORDER BY v.peer)
     FROM hub_voice v JOIN hub_profiles u ON u.uid=v.uid JOIN hub_people m ON v.uid=m.uid AND m.sid=v.sid JOIN hub_roles r ON r.sid=m.sid AND r.title=m.badge
     WHERE v.ch=cid AND v.seen>now()-interval '20 seconds'),
   'packets',coalesce((SELECT jsonb_agg(jsonb_build_object('id',q.id,'src',q.src,'packet',q.packet) ORDER BY q.id) FROM hub_signals q WHERE q.dst=voice0.peer),'[]'));
 END IF;
 IF tid IS NOT NULL AND (c.kind<>'forum' OR NOT EXISTS(SELECT 1 FROM hub_posts WHERE id=tid AND ch=cid AND parent IS NULL AND NOT hidden)) THEN
   RAISE EXCEPTION 'Тема недоступна' USING ERRCODE='P7001'; END IF;
 IF op='feed' THEN
  RETURN jsonb_build_object('posts',coalesce((SELECT jsonb_agg(t ORDER BY t.id) FROM (
   SELECT x.id,x.created,x.body,x.title,x.tag,x.pinned,x.solved,x.parent,x.bot,u.handle AS name,x.uid=actor AS mine,
    (SELECT count(*) FROM hub_posts y WHERE y.ch=cid AND y.parent=x.id AND NOT y.hidden) AS replies,
    (SELECT count(*) FROM hub_votes WHERE post_id=x.id AND yes) AS agree,
    (SELECT count(*) FROM hub_votes WHERE post_id=x.id AND NOT yes) AS disagree,
    (SELECT yes FROM hub_votes WHERE post_id=x.id AND uid=actor) AS vote
   FROM hub_posts x LEFT JOIN hub_profiles u ON u.uid=x.uid
   WHERE x.ch=cid AND x.parent IS NOT DISTINCT FROM tid AND NOT x.hidden AND x.id<coalesce((p->>'before')::bigint,9223372036854775807)
    AND (coalesce(p->>'q','')='' OR strpos(lower(x.body||' '||x.title),lower(left(p->>'q',80)))>0)
    AND (coalesce(p->>'tag','')='' OR x.tag=p->>'tag')
   ORDER BY x.id DESC LIMIT 50)t),'[]'),
   'root',(SELECT jsonb_build_object('id',x.id,'title',x.title,'body',x.body,'mine',x.uid=actor,'name',u.handle,'solved',x.solved) FROM hub_posts x LEFT JOIN hub_profiles u ON u.uid=x.uid WHERE x.id=tid AND x.ch=cid AND NOT x.hidden));
 END IF;
 IF op IN ('hide','pin','solution','vote') THEN
  SELECT * INTO post0 FROM hub_posts WHERE id=mid AND ch=cid AND NOT hidden;
  IF NOT FOUND THEN RAISE EXCEPTION 'Запись недоступна' USING ERRCODE='P7001'; END IF;
  IF op='hide' AND (mod0 OR post0.uid=actor) THEN
    UPDATE hub_posts SET hidden=true,body='Удалено',title='' WHERE id=mid;
    UPDATE hub_posts SET solved=NULL WHERE id=post0.parent AND solved=mid;
  ELSIF op='pin' AND mod0 AND post0.parent IS NULL AND c.kind='forum' THEN
    UPDATE hub_posts SET pinned=NOT pinned WHERE id=mid;
  ELSIF op='solution' AND post0.parent IS NOT NULL THEN
    UPDATE hub_posts SET solved=CASE WHEN solved=mid THEN NULL ELSE mid END WHERE id=post0.parent AND (uid=actor OR mod0) AND NOT hidden;
    IF NOT FOUND THEN RAISE EXCEPTION 'Только автор или модератор' USING ERRCODE='P7001'; END IF;
  ELSIF op='vote' AND post0.tag='poll' AND role0.post AND coalesce(author.muted_until<=now(),true) THEN
    INSERT INTO hub_votes VALUES(mid,actor,(p->>'yes')::boolean) ON CONFLICT(post_id,uid) DO UPDATE SET yes=excluded.yes;
  ELSE RAISE EXCEPTION 'Действие недоступно' USING ERRCODE='P7001'; END IF;
  RETURN '{}';
 END IF;
 IF op='send' AND role0.post AND coalesce(author.muted_until<=now(),true) THEN
  PERFORM pg_advisory_xact_lock(hashtextextended('post:'||actor,0));
  IF EXISTS(SELECT 1 FROM hub_posts WHERE uid=actor AND nonce=(p->>'nonce')::uuid) THEN RETURN '{}'; END IF;
  IF (SELECT count(*) FROM hub_posts WHERE uid=actor AND created>now()-interval '10 seconds')>=6 THEN
    RAISE EXCEPTION 'Слишком часто. Подождите 10 секунд' USING ERRCODE='P7001'; END IF;
  IF coalesce(length(msg),0) NOT BETWEEN 1 AND 2000 THEN RAISE EXCEPTION 'Введите от 1 до 2000 символов' USING ERRCODE='P7001'; END IF;
  IF c.kind='forum' AND tid IS NULL THEN
   tag0:=p->>'tag';
   IF coalesce(length(nm),0) NOT BETWEEN 1 AND 96 OR coalesce(tag0,'') NOT IN ('question','idea','discussion') THEN RAISE EXCEPTION 'Укажите название и тег темы' USING ERRCODE='P7001'; END IF;
  ELSE nm:='';tag0:=''; END IF;
  IF NOT mod0 AND ((s.no_links AND (msg||' '||nm) ~* '(https?://|www[.]|discord[.]gg/|t[.]me/)') OR
     EXISTS(SELECT 1 FROM regexp_split_to_table(s.keywords,',') word WHERE length(trim(word))>0 AND strpos(lower(msg||' '||nm),trim(word))>0)) THEN
   RAISE EXCEPTION 'Автомодерация отклонила публикацию. Проверьте правила сервера' USING ERRCODE='P7001'; END IF;
  IF left(msg,1)='/' AND nm='' THEN
    cmd:=lower(split_part(msg,' ',1));bid:=s.bot;
    CASE cmd
     WHEN '/help' THEN msg:='/'||s.command||' — ответ бота · /who — участники · /roll — кубик · /poll вопрос — голосование';
     WHEN '/who' THEN msg:='Участников на сервере — '||(SELECT count(*) FROM hub_people WHERE sid=sid0);
     WHEN '/roll' THEN msg:='@'||actor_name||' бросает кубик · '||(1+floor(random()*6)::int);
     WHEN '/poll' THEN
       msg:=btrim(substr(msg,6));tag0:='poll';
       IF length(msg)=0 THEN RAISE EXCEPTION 'Добавьте вопрос после /poll' USING ERRCODE='P7001'; END IF;
     WHEN '/'||s.command THEN msg:=s.reply;
     ELSE RAISE EXCEPTION 'Неизвестная команда. Наберите /help' USING ERRCODE='P7001';
    END CASE;
  END IF;
  INSERT INTO hub_posts(ch,uid,title,tag,body,parent,bot,nonce) VALUES(cid,actor,nm,tag0,msg,tid,bid,(p->>'nonce')::uuid)
    RETURNING id INTO mid;
  RETURN jsonb_build_object('id',mid);
 END IF;
 RAISE EXCEPTION 'Действие недоступно для вашей роли' USING ERRCODE='P7001';
END
$hub$;
