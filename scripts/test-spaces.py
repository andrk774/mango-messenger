"""Exercise database-level authorization, role changes and message delivery in a disposable PostgreSQL schema."""
from pathlib import Path as P
import os,psycopg,json,uuid
def go(n):
 c=psycopg.connect(os.environ['SPACES_TEST_URL'])
 schema='test_rooms_'+uuid.uuid4().hex
 mango=n=='mango'
 u='uuid' if mango else 'bigint'
 users=[str(uuid.uuid4()) if mango else i for i in range(1,5)]
 c.execute(f"""create schema {schema};set search_path to {schema},public;
  create table users (id {u} primary key,username text,email_verified boolean default true,banned_at timestamp,deleted_at timestamp,bot_community_id bigint,message_privacy text default 'everyone');
  create table blocks (blocker_id {u},blocked_id {u}); create table follows(follower_id {u},followee_id {u});
  create table user_blocks (user_id {u});create table conversations(user_a {u},user_b {u},type text,direct_key text,deleted_at timestamp);""")
 for k,v in enumerate(users):c.execute('insert into users(id,username) values (%s,%s)',(v,'person'+str(k)))
 c.execute((P(__file__).resolve().parents[1]/'backend/app/src/main/resources/db/migration/V041__spaces.sql').read_text())
 num=0
 def run(i,op,deny=False,**p):
  nonlocal num
  try:
   with c.transaction():
    v=c.execute('select hub_run(%s,%s::jsonb)',(users[i],json.dumps(dict(op=op,**p)))).fetchone()[0]
    num+=1
    if deny: raise AssertionError('accepted '+op)
    return v
  except psycopg.DatabaseError as e:
   if not deny or e.sqlstate!='P7001':print('op',op);raise
   num+=1
 def lock(a,b):
  return c.execute('select hub_dm_allowed(%s::'+u+',%s::'+u+')',(users[a],users[b])).fetchone()[0]
 assert lock(0,1);run(1,'approval',enabled=True);assert not lock(0,1)
 run(0,'request',name='person1',text='Hello')
 assert len(run(1,'home')['inbox'])==1
 run(1,'answer',name='person0',yes=True);assert lock(0,1)
 sid=run(0,'create',name='Лаборатория')['sid']
 def f(i,op,**p):return run(i,op,sid=sid,**p)
 state=f(0,'state');ch,forum,voice=[x['id'] for x in state['channels']]
 run(1,'state',sid=sid,deny=True)
 run(1,'join',code=state['invite']);f(1,'rotate',deny=True);f(0,'rotate')
 run(2,'join',code=state['invite'],deny=True)
 assert 'invite' not in f(1,'state')
 f(1,'interests',topics=['Общение','Неверно']);assert f(1,'state')['topics']==['Общение']
 f(0,'channel',name='Встреча',category='Дела',kind='voice')
 f(0,'rules',links=True,keywords='спам,флуд',intro='!',bot='Лис',command='menu',reply='Помощь')
 def send(i,t,ci=ch,**p):return f(i,'send',ch=ci,text=t,nonce=str(uuid.uuid4()),**p)
 send(1,'https://example.org',deny=True);send(1,'СПАМ',deny=True)
 send(1,'/menu'); assert f(1,'feed',ch=ch)['posts'][0]['body']=='Помощь'
 a=send(0,'/poll Идём?')['id'];f(1,'vote',ch=ch,mid=a,yes=True);f(1,'vote',ch=ch,mid=a,yes=False)
 assert f(0,'feed',ch=ch)['posts'][-1]['disagree']==1
 topic=send(1,'Test',forum,name='Первая',tag='question')['id']
 ans=send(0,'Hello',forum,thread=topic)['id'];f(1,'solution',ch=forum,mid=ans)
 assert f(0,'feed',ch=forum,thread=topic)['root']['solved']==ans
 f(1,'hide',ch=forum,mid=ans,deny=True);f(0,'pin',ch=forum,mid=topic)
 p1=f(0,'connect',ch=voice)['peer'];p2=f(1,'connect',ch=voice)['peer']
 f(0,'signal',ch=voice,peer=p1,to=p2,packet={'type':'offer','sdp':'test'})
 f(1,'pulse',ch=voice,peer=p1,deny=True)
 packet=f(1,'pulse',ch=voice,peer=p2)['packets'][0]
 assert not f(1,'pulse',ch=voice,peer=p2,ack=packet['id'])['packets']
 f(0,'role',name='Гости',post=False,speak=True,share=False,moderate=False)
 f(1,'assign',name='person0',badge='Гости',deny=True);f(0,'assign',name='person1',badge='Гости')
 f(1,'pulse',ch=voice,peer=p2,deny=True);p2=f(1,'connect',ch=voice)['peer']
 f(1,'pulse',ch=voice,peer=p2,screen=True,deny=True)
 f(1,'signal',ch=voice,peer=p2,to=p1,packet={'type':'offer','sdp':'v=0\r\nm=video 9 RTP/AVP 96\r\na=sendrecv\r\n'},deny=True)
 f(1,'signal',ch=voice,peer=p2,to=p1,packet={'type':'offer','sdp':'v=0\r\nm=video 9 RTP/AVP 96\r\na=recvonly\r\n'})
 f(0,'mute',name='person1',enabled=True)
 f(1,'pulse',ch=voice,peer=p2,deny=True)
 f(1,'connect',ch=voice,deny=True)
 f(0,'mute',name='person1',enabled=False)
 send(1,'Нет',deny=True);f(1,'kick',name='person0',deny=True)
 f(0,'kick',name='person1');f(1,'state',deny=True);run(1,'join',code=f(0,'state')['invite'],deny=True)
 print(n,num,'passed')
 c.rollback()
go('mango')
