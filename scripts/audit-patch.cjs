const fs=require('fs'), cp=require('child_process'), path=require('path');
const base='docs/audit-2026-12-01', before=base+'/evidence/before';
const read=p=>fs.readFileSync(p,'utf8').replace(/\r\n/g,'\n');
const runtime={
 'android/core/sync/src/main/kotlin/com/mango/core/sync/EventApplier.kt':'EventApplier.kt',
 'android/core/sync/src/main/kotlin/com/mango/core/sync/SyncEngine.kt':'SyncEngine.kt',
 'android/core/network/src/main/kotlin/com/mango/core/network/auth/SessionManager.kt':'SessionManager.kt',
 'android/core/network/src/main/kotlin/com/mango/core/network/auth/AuthInterceptors.kt':'AuthInterceptors.kt',
 'backend/auth/src/main/kotlin/com/mango/backend/auth/TokenService.kt':'TokenService.kt',
 'backend/realtime/src/main/kotlin/com/mango/backend/realtime/RealtimeRoutes.kt':'RealtimeRoutes.kt',
 'backend/common/src/main/kotlin/com/mango/backend/common/SessionRevocations.kt':'SessionRevocations.kt',
 'docs/adr/0017-session-revocation-list.md':'0017-session-revocation-list.md'};
let f='backend/app/src/main/kotlin/com/mango/backend/app/OwnerCommand.kt';
let s=read(f).replace('        println("       app --migrate-only (separate migration job; no HTTP listener)")\n','');
s=s.replace(/    if \(args.contentEquals\(arrayOf\("--migrate-only"\)\)\) \{[\s\S]*?\n    \}\n(?=    if \(args.size)/,'');
fs.writeFileSync(before+'/OwnerCommand.kt',s);runtime[f]='OwnerCommand.kt';
f='backend/app/src/test/kotlin/com/mango/backend/app/IntegrationTestBase.kt';s=read(f);
s=s.replace('import java.time.Instant','import org.testcontainers.containers.PostgreSQLContainer\nimport java.time.Instant')
 .replace('        revocations: com.mango.backend.common.SessionRevocations = com.mango.backend.common.InMemorySessionRevocations(time),\n','')
 .replace('                    revocations = revocations,\n','')
 .replace('        val postgres = AuditTestDatabase()','        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer("postgres:17-alpine")\n            .withDatabaseName("mango_test")\n            .withUsername("mango")\n            .withPassword("mango")');
fs.writeFileSync(before+'/IntegrationTestBase.kt',s);runtime[f]='IntegrationTestBase.kt';
f='backend/app/src/test/kotlin/com/mango/backend/app/AuthFlowIntegrationTest.kt';s=read(f).replace(/    @Test\n    fun `database denies revoked tokens even when revocation cache misses`[\s\S]*?\n        \}\n\n/,'');
fs.writeFileSync(before+'/AuthFlowIntegrationTest.kt',s);runtime[f]='AuthFlowIntegrationTest.kt';
for(const f of ['android/core/sync/src/test/kotlin/com/mango/core/sync/EventApplierTest.kt','backend/app/src/test/kotlin/com/mango/backend/app/RealtimeIntegrationTest.kt','backend/auth/src/test/kotlin/com/mango/backend/auth/TokenServiceTest.kt']) {
 const n=path.basename(f);fs.writeFileSync(before+'/'+n,cp.execFileSync('git',['show','HEAD:'+f]));runtime[f]=n;
}
let patch='';
for(const [f,n] of Object.entries(runtime)) {
 const p=cp.spawnSync('git',['diff','--no-index','--',before+'/'+n,f],{encoding:'utf8'});
 if(p.status>1)throw Error(p.stderr);
 let d=p.stdout.replace(/^diff --git .*$/m,`diff --git a/${f} b/${f}`).replace(/^--- .*$/m,`--- a/${f}`).replace(/^\+\+\+ .*$/m,`+++ b/${f}`);
 patch+=d;
}
const added=['backend/app/src/test/kotlin/com/mango/backend/app/AuditTestDatabase.kt','android/core/network/src/test/kotlin/com/mango/core/network/SessionRefreshTest.kt','infrastructure/docker/runtime-role.sql','scripts/audit-bundle.gradle','scripts/AuditJUnitRunner.java','scripts/audit-messenger-lab.py','scripts/audit-messenger-run.py','scripts/audit-messenger-role-check.py',base+'/DATABASE_ROLES.md',base+'/REPORT.md',base+'/PR_DESCRIPTION.md'];
for(const f of added){const lines=read(f).replace(/\n$/,'').split('\n');patch+=`diff --git a/${f} b/${f}\nnew file mode 100644\n--- /dev/null\n+++ b/${f}\n@@ -0,0 +1,${lines.length} @@\n`+lines.map(l=>'+'+l).join('\n')+'\n';}
fs.writeFileSync(base+'/audit-changes.patch',patch);
console.log('Audit-only patch generated; '+Object.keys(runtime).length+' changed files and '+added.length+' additions');
