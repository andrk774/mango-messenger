//! Client-only MLS state transitions. The returned state contains private keys:
//! callers MUST encrypt it locally and commit it atomically with the outbox/inbox.
//! Never upload State, log requests, or use this engine on the delivery server.
use base64::{engine::general_purpose::STANDARD as B64, Engine};
use openmls::prelude::tls_codec::{Deserialize as TlsDeserialize, Serialize as TlsSerialize};
use openmls::prelude::*;
use openmls_basic_credential::SignatureKeyPair;
use openmls_rust_crypto::OpenMlsRustCrypto;
use openmls_traits::OpenMlsProvider;
use openmls_traits::signatures::Signer;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, BTreeSet};

mod attachments;
#[cfg(not(target_arch = "wasm32"))]
mod jni_bridge;
mod recovery;

const SUITE: Ciphersuite = Ciphersuite::MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519;
const MAX_STATE: usize = 32 * 1024 * 1024;
const MAX_WIRE: usize = 2 * 1024 * 1024;
// Private-use MLS extension. Authenticated as part of GroupContext/Welcome,
// never inferred from mutable HTTP administrator flags.
const POLICY_EXTENSION: u16 = 0xff01;

#[derive(Serialize, Deserialize, Clone, PartialEq, Eq)]
#[serde(deny_unknown_fields)]
struct GroupPolicy {
    version: u32,
    controller: String,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    recovery_controllers: Vec<String>,
}
impl GroupPolicy {
    fn validate(&self) -> Result<()> {
        if ![1, 2].contains(&self.version) || (self.version == 1 && !self.recovery_controllers.is_empty()) {
            return Err("INVALID_GROUP_POLICY");
        }
        identifier(&self.controller)?;
        if self.recovery_controllers.len() > 8 { return Err("INVALID_GROUP_POLICY"); }
        let mut unique = BTreeSet::from([self.controller.as_str()]);
        for account in &self.recovery_controllers {
            identifier(account)?;
            if !unique.insert(account) { return Err("INVALID_GROUP_POLICY"); }
        }
        Ok(())
    }
    fn can_manage(&self, account: &str) -> bool {
        self.controller == account || self.recovery_controllers.iter().any(|item| item == account)
    }
}
fn capabilities() -> Capabilities {
    Capabilities::builder().extensions(vec![ExtensionType::Unknown(POLICY_EXTENSION)]).build()
}
fn group_policy(group: &MlsGroup) -> Result<GroupPolicy> {
    let extension = group.extensions().unknown(POLICY_EXTENSION).ok_or("GROUP_POLICY_MISSING")?;
    let policy: GroupPolicy = serde_json::from_slice(&extension.0).map_err(|_| "INVALID_GROUP_POLICY")?;
    policy.validate()?;
    Ok(policy)
}

type Result<T> = std::result::Result<T, &'static str>;

#[derive(Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(deny_unknown_fields)]
pub struct DeviceIdentity {
    pub account_id: String,
    pub device_id: String,
    pub signing_key: String,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct State {
    version: u32,
    revision: u64,
    identity: DeviceIdentity,
    // Only explicitly verified device keys may become members of an MLS group.
    trusted: BTreeMap<String, DeviceIdentity>,
    groups: Vec<String>,
    storage: BTreeMap<String, String>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Request {
    state: Option<State>,
    command: String,
    #[serde(default)]
    args: Value,
}

struct Device {
    provider: OpenMlsRustCrypto,
    signer: SignatureKeyPair,
    state: State,
}

fn encoded(bytes: impl AsRef<[u8]>) -> String {
    B64.encode(bytes)
}
fn decoded(value: &str, limit: usize) -> Result<Vec<u8>> {
    if value.len() > limit.saturating_mul(4) / 3 + 8 {
        return Err("TOO_LARGE");
    }
    let data = B64.decode(value).map_err(|_| "INVALID_BASE64")?;
    if data.len() > limit {
        return Err("TOO_LARGE");
    }
    Ok(data)
}
fn arg<'a>(args: &'a Value, name: &str) -> Result<&'a str> {
    args.get(name)
        .and_then(Value::as_str)
        .ok_or("MISSING_ARGUMENT")
}
fn identifier(value: &str) -> Result<()> {
    if value.is_empty()
        || value.len() > 128
        || !value
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-')
    {
        return Err("INVALID_IDENTIFIER");
    }
    Ok(())
}
fn credential(identity: &DeviceIdentity) -> Vec<u8> {
    format!(
        "mango-e2ee-v1:{}:{}",
        identity.account_id, identity.device_id
    )
    .into_bytes()
}
fn fingerprint(identity: &DeviceIdentity) -> String {
    let mut hash = Sha256::new();
    hash.update(credential(identity));
    hash.update(&identity.signing_key);
    hash.finalize().iter().map(|x| format!("{x:02x}")).collect()
}

impl Device {
    fn new(account: &str, device: &str) -> Result<Self> {
        identifier(account)?;
        identifier(device)?;
        let provider = OpenMlsRustCrypto::default();
        let signer = SignatureKeyPair::new(SUITE.signature_algorithm())
            .map_err(|_| "KEY_GENERATION_FAILED")?;
        signer
            .store(provider.storage())
            .map_err(|_| "STORAGE_FAILED")?;
        let identity = DeviceIdentity {
            account_id: account.into(),
            device_id: device.into(),
            signing_key: encoded(signer.public()),
        };
        let trusted = BTreeMap::from([(device.into(), identity.clone())]);
        Ok(Self {
            provider,
            signer,
            state: State {
                version: 1,
                revision: 0,
                identity,
                trusted,
                groups: vec![],
                storage: BTreeMap::new(),
            },
        })
    }
    fn load(state: State) -> Result<Self> {
        if state.version != 1 {
            return Err("UNSUPPORTED_STATE");
        }
        identifier(&state.identity.account_id)?;
        identifier(&state.identity.device_id)?;
        let provider = OpenMlsRustCrypto::default();
        let mut map = provider
            .storage()
            .values
            .write()
            .map_err(|_| "STORAGE_FAILED")?;
        let mut total = 0usize;
        for (key, value) in &state.storage {
            let k = decoded(key, MAX_STATE)?;
            let v = decoded(value, MAX_STATE)?;
            total = total.checked_add(k.len() + v.len()).ok_or("TOO_LARGE")?;
            if total > MAX_STATE {
                return Err("TOO_LARGE");
            }
            map.insert(k, v);
        }
        drop(map);
        let public = decoded(&state.identity.signing_key, 32)?;
        let signer =
            SignatureKeyPair::read(provider.storage(), &public, SUITE.signature_algorithm())
                .ok_or("KEY_UNAVAILABLE")?;
        if state.trusted.get(&state.identity.device_id) != Some(&state.identity) {
            return Err("IDENTITY_MISMATCH");
        }
        Ok(Self {
            provider,
            signer,
            state,
        })
    }
    fn save(mut self, output: Value) -> Result<Value> {
        self.state.storage = self
            .provider
            .storage()
            .values
            .read()
            .map_err(|_| "STORAGE_FAILED")?
            .iter()
            .map(|(k, v)| (encoded(k), encoded(v)))
            .collect();
        self.state.revision = self
            .state
            .revision
            .checked_add(1)
            .ok_or("REVISION_EXHAUSTED")?;
        let result = json!({"ok":true,"state":self.state,"output":output});
        if result.to_string().len() > MAX_STATE - 256 * 1024 {
            return Err("STATE_CAPACITY_EXCEEDED");
        }
        Ok(result)
    }
    fn identity(&self) -> CredentialWithKey {
        CredentialWithKey {
            credential: BasicCredential::new(credential(&self.state.identity)).into(),
            signature_key: self.signer.to_public_vec().into(),
        }
    }
    fn group(&self, id: &str) -> Result<MlsGroup> {
        identifier(id)?;
        if !self.state.groups.iter().any(|g| g == id) {
            return Err("GROUP_UNAVAILABLE");
        }
        MlsGroup::load(self.provider.storage(), &GroupId::from_slice(id.as_bytes()))
            .map_err(|_| "STORAGE_FAILED")?
            .ok_or("GROUP_UNAVAILABLE")
    }
    fn verify_key(&self, cred: &Credential, key: &[u8]) -> Result<()> {
        if self
            .state
            .trusted
            .values()
            .any(|d| cred.serialized_content() == credential(d) && d.signing_key == encoded(key))
        {
            Ok(())
        } else {
            Err("UNVERIFIED_DEVICE")
        }
    }
    fn verify_members(&self, group: &MlsGroup) -> Result<()> {
        let mut credentials = BTreeSet::new();
        for member in group.members() {
            self.verify_key(&member.credential, &member.signature_key)?;
            if !credentials.insert(member.credential.serialized_content().to_vec()) {
                return Err("DUPLICATE_DEVICE");
            }
        }
        Ok(())
    }
    fn member_accounts(&self, group: &MlsGroup) -> BTreeSet<String> {
        group.members().filter_map(|member| self.state.trusted.values()
            .find(|d| member.credential.serialized_content() == credential(d)))
            .map(|d| d.account_id.clone()).collect()
    }
    fn verify_controllers(&self, group: &MlsGroup, policy: &GroupPolicy) -> Result<()> {
        let accounts = self.member_accounts(group);
        if !accounts.contains(&policy.controller) || policy.recovery_controllers.iter().any(|a| !accounts.contains(a)) {
            return Err("CONTROLLER_MUST_BE_MEMBER");
        }
        Ok(())
    }
    // Compare the complete context, not merely the private extension: an
    // authorized controller may not strip required capabilities or combine a
    // transfer with a hidden membership change.
    fn verify_policy_transition(&self, before: &MlsGroup, after: &MlsGroup) -> Result<()> {
        let old = group_policy(before)?;
        let new = group_policy(after)?;
        let other_extensions = |g: &MlsGroup| g.extensions().iter()
            .filter(|e| e.extension_type() != ExtensionType::Unknown(POLICY_EXTENSION))
            .cloned().collect::<Vec<_>>();
        if other_extensions(before) != other_extensions(after) { return Err("GROUP_POLICY_CHANGED"); }
        if new != old {
            if new.version != 2 { return Err("GROUP_POLICY_DOWNGRADE"); }
            let members = |g: &MlsGroup| g.members().map(|m| (m.credential.serialized_content().to_vec(), m.signature_key)).collect::<BTreeSet<_>>();
            if members(before) != members(after) { return Err("POLICY_MEMBERSHIP_CHANGE"); }
            self.verify_controllers(after, &new)?;
        }
        // Removing a lost primary device is allowed if a pre-authorized backup
        // survives. A policy may temporarily name an absent account, never a
        // group with no remaining authorized controller.
        if !self.member_accounts(after).iter().any(|a| new.can_manage(a)) {
            return Err("LAST_CONTROLLER_REMOVAL");
        }
        Ok(())
    }
    fn execute(&mut self, command: &str, args: &Value) -> Result<Value> {
        match command {
            "session_proof" => {
                let session = arg(args, "session_id")?;
                identifier(session)?;
                let challenge = arg(args, "challenge")?;
                let nonce = decoded(challenge, 32)?;
                if nonce.len() != 32 || encoded(&nonce) != challenge { return Err("INVALID_CHALLENGE"); }
                let message = format!("mango-e2ee-session-v1\n{}\n{}\n{}\n{}",
                    self.state.identity.account_id, session, self.state.identity.device_id, challenge);
                let signature = self.signer.sign(message.as_bytes()).map_err(|_| "SIGNING_FAILED")?;
                Ok(json!({"signature": encoded(signature)}))
            }
            "identity" => Ok(
                json!({"identity":self.state.identity,"fingerprint":fingerprint(&self.state.identity)}),
            ),
            "group_info" => {
                let group = self.group(arg(args, "group_id")?)?;
                self.verify_members(&group)?;
                let members: Vec<_> = group
                    .members()
                    .map(|m| {
                        self.state
                            .trusted
                            .values()
                            .find(|d| m.credential.serialized_content() == credential(d))
                            .cloned()
                    })
                    .collect();
                Ok(
                    json!({"epoch":group.epoch().as_u64(),"members":members,"commit_pending":group.pending_commit().is_some(),"controller":group_policy(&group)?.controller,"recovery_controllers":group_policy(&group)?.recovery_controllers,"policy":group_policy(&group)?,"can_manage":group_policy(&group)?.can_manage(&self.state.identity.account_id)}),
                )
            }
            "trust_device" => {
                let identity: DeviceIdentity = serde_json::from_value(
                    args.get("identity").cloned().ok_or("MISSING_ARGUMENT")?,
                )
                .map_err(|_| "INVALID_IDENTITY")?;
                identifier(&identity.account_id)?;
                identifier(&identity.device_id)?;
                if decoded(&identity.signing_key, 32)?.len() != 32 {
                    return Err("INVALID_IDENTITY");
                }
                // The confirmation comes from a verified QR/fingerprint, never from the relay response alone.
                if arg(args, "confirmed_fingerprint")? != fingerprint(&identity) {
                    return Err("FINGERPRINT_MISMATCH");
                }
                if let Some(previous) = self.state.trusted.get(&identity.device_id) {
                    if previous != &identity {
                        return Err("IDENTITY_CHANGED");
                    }
                }
                self.state
                    .trusted
                    .insert(identity.device_id.clone(), identity);
                Ok(json!({"trusted":true}))
            }
            "key_package" => {
                let package = KeyPackage::builder()
                    .leaf_node_capabilities(capabilities())
                    .build(SUITE, &self.provider, &self.signer, self.identity())
                    .map_err(|_| "PACKAGE_FAILED")?;
                Ok(
                    json!({"key_package":encoded(package.key_package().tls_serialize_detached().map_err(|_| "SERIALIZATION_FAILED")?)}),
                )
            }
            "create" => {
                let id = arg(args, "group_id")?;
                identifier(id)?;
                if self.state.groups.iter().any(|g| g == id) {
                    return Err("GROUP_EXISTS");
                }
                let config = MlsGroupCreateConfig::builder()
                    .ciphersuite(SUITE)
                    .use_ratchet_tree_extension(true)
                    .capabilities(capabilities())
                    .with_group_context_extensions(Extensions::from_vec(vec![
                        Extension::Unknown(POLICY_EXTENSION, UnknownExtension(serde_json::to_vec(&GroupPolicy {version:1,controller:self.state.identity.account_id.clone(),recovery_controllers:vec![]}).map_err(|_| "SERIALIZATION_FAILED")?)),
                        Extension::RequiredCapabilities(RequiredCapabilitiesExtension::new(&[ExtensionType::Unknown(POLICY_EXTENSION)], &[], &[])),
                    ]).map_err(|_| "INVALID_GROUP_POLICY")?)
                    .build();
                let group = MlsGroup::new_with_group_id(
                    &self.provider,
                    &self.signer,
                    &config,
                    GroupId::from_slice(id.as_bytes()),
                    self.identity(),
                )
                .map_err(|_| "GROUP_CREATION_FAILED")?;
                self.state.groups.push(id.into());
                Ok(json!({"group_id":id,"epoch":group.epoch().as_u64()}))
            }
            "add" => {
                let mut group = self.group(arg(args, "group_id")?)?;
                self.verify_members(&group)?;
                if !group_policy(&group)?.can_manage(&self.state.identity.account_id) { return Err("GROUP_CONTROLLER_REQUIRED"); }
                let inputs = args
                    .get("key_packages")
                    .and_then(Value::as_array)
                    .ok_or("MISSING_ARGUMENT")?;
                if inputs.is_empty() || inputs.len() > 256 {
                    return Err("INVALID_MEMBER_COUNT");
                }
                let mut packages = Vec::new();
                let mut identities: BTreeSet<Vec<u8>> = group
                    .members()
                    .map(|m| m.credential.serialized_content().to_vec())
                    .collect();
                let mut members: Vec<String> = self
                    .state
                    .trusted
                    .values()
                    .filter(|d| identities.contains(&credential(d)))
                    .map(|d| d.device_id.clone())
                    .collect();
                let expected = args.get("expected_devices").and_then(Value::as_array);
                if expected.is_some_and(|items| items.len() != inputs.len()) {
                    return Err("PACKAGE_DEVICE_MISMATCH");
                }
                for (index, input) in inputs.iter().enumerate() {
                    let bytes = decoded(input.as_str().ok_or("INVALID_PACKAGE")?, MAX_WIRE)?;
                    let kp = KeyPackageIn::tls_deserialize_exact(bytes)
                        .map_err(|_| "INVALID_PACKAGE")?
                        .validate(self.provider.crypto(), ProtocolVersion::Mls10)
                        .map_err(|_| "INVALID_PACKAGE")?;
                    self.verify_key(
                        kp.leaf_node().credential(),
                        kp.leaf_node().signature_key().as_slice(),
                    )?;
                    if !identities.insert(kp.leaf_node().credential().serialized_content().to_vec())
                    {
                        return Err("DUPLICATE_DEVICE");
                    }
                    let identity = self
                        .state
                        .trusted
                        .values()
                        .find(|d| kp.leaf_node().credential().serialized_content() == credential(d))
                        .ok_or("UNVERIFIED_DEVICE")?;
                    if expected.is_some_and(|items| {
                        items[index].as_str() != Some(identity.device_id.as_str())
                    }) {
                        return Err("PACKAGE_DEVICE_MISMATCH");
                    }
                    members.push(identity.device_id.clone());
                    packages.push(kp);
                }
                let (commit, welcome, _) = group
                    .add_members(&self.provider, &self.signer, &packages)
                    .map_err(|_| "COMMIT_FAILED")?;
                Ok(
                    json!({"commit":encoded(commit.to_bytes().map_err(|_| "SERIALIZATION_FAILED")?),"welcome":encoded(welcome.to_bytes().map_err(|_| "SERIALIZATION_FAILED")?),"epoch":group.epoch().as_u64(),"members":members}),
                )
            }
            "set_controllers" => {
                let mut group = self.group(arg(args, "group_id")?)?;
                self.verify_members(&group)?;
                let current = group_policy(&group)?;
                if !current.can_manage(&self.state.identity.account_id) { return Err("GROUP_CONTROLLER_REQUIRED"); }
                let expected: GroupPolicy = serde_json::from_value(args.get("expected_policy").cloned().ok_or("MISSING_ARGUMENT")?).map_err(|_| "INVALID_GROUP_POLICY")?;
                expected.validate()?;
                if current != expected { return Err("GROUP_POLICY_CONFLICT"); }
                let next: GroupPolicy = serde_json::from_value(args.get("policy").cloned().ok_or("MISSING_ARGUMENT")?).map_err(|_| "INVALID_GROUP_POLICY")?;
                next.validate()?;
                if next.version != 2 { return Err("INVALID_GROUP_POLICY"); }
                self.verify_controllers(&group, &next)?;
                let mut extensions: Vec<_> = group.extensions().iter().filter(|e| e.extension_type() != ExtensionType::Unknown(POLICY_EXTENSION)).cloned().collect();
                extensions.push(Extension::Unknown(POLICY_EXTENSION, UnknownExtension(serde_json::to_vec(&next).map_err(|_| "SERIALIZATION_FAILED")?)));
                let (commit, _, _) = group.update_group_context_extensions(&self.provider,
                    Extensions::from_vec(extensions).map_err(|_| "INVALID_GROUP_POLICY")?, &self.signer).map_err(|_| "COMMIT_FAILED")?;
                let members: Vec<_> = group.members().filter_map(|m| self.state.trusted.values().find(|d| m.credential.serialized_content() == credential(d)))
                    .map(|d| d.device_id.clone()).collect();
                Ok(json!({"commit":encoded(commit.to_bytes().map_err(|_| "SERIALIZATION_FAILED")?),"epoch":group.epoch().as_u64(),"members":members}))
            }
            "commit_accepted" => {
                let mut group = self.group(arg(args, "group_id")?)?;
                let before = self.group(arg(args, "group_id")?)?;
                if group.pending_commit().is_none() {
                    return Err("NO_PENDING_COMMIT");
                }
                group
                    .merge_pending_commit(&self.provider)
                    .map_err(|_| "COMMIT_FAILED")?;
                self.verify_members(&group)?;
                self.verify_policy_transition(&before, &group)?;
                Ok(json!({"epoch":group.epoch().as_u64()}))
            }
            "rebase_membership" => {
                let group = self.group(arg(args, "group_id")?)?;
                self.verify_members(&group)?;
                let old_epoch = args.get("old_epoch").and_then(Value::as_u64).ok_or("MISSING_ARGUMENT")?;
                if group.pending_commit().is_some() || group.epoch().as_u64() <= old_epoch {
                    return Err("AUTHENTICATED_EPOCH_REQUIRED");
                }
                let present: BTreeSet<_> = group.members().map(|m| m.credential.serialized_content().to_vec()).collect();
                let mut retry = args.clone();
                let command = arg(args, "membership_command")?;
                if command == "set_controllers" {
                    let current = group_policy(&group)?;
                    let expected: GroupPolicy = serde_json::from_value(args.get("expected_policy").cloned().ok_or("MISSING_ARGUMENT")?).map_err(|_| "INVALID_GROUP_POLICY")?;
                    let next: GroupPolicy = serde_json::from_value(args.get("policy").cloned().ok_or("MISSING_ARGUMENT")?).map_err(|_| "INVALID_GROUP_POLICY")?;
                    expected.validate()?; next.validate()?;
                    if current == next { return Ok(json!({"no_change":true,"epoch":group.epoch().as_u64()})); }
                    if current != expected || !current.can_manage(&self.state.identity.account_id) {
                        // A signed competing decision wins. Do not leave a stale
                        // intent blocking every subsequent message, nor overwrite it.
                        return Ok(json!({"no_change":true,"policy_conflict":true,"epoch":group.epoch().as_u64()}));
                    }
                    return self.execute(command, &retry);
                }
                if !group_policy(&group)?.can_manage(&self.state.identity.account_id) { return Err("GROUP_CONTROLLER_REQUIRED"); }
                match command {
                    "add" => {
                        let packages = args.get("key_packages").and_then(Value::as_array).ok_or("MISSING_ARGUMENT")?;
                        let devices = args.get("expected_devices").and_then(Value::as_array).ok_or("MISSING_ARGUMENT")?;
                        if packages.is_empty() || packages.len() != devices.len() || packages.len() > 256 {
                            return Err("PACKAGE_DEVICE_MISMATCH");
                        }
                        let mut keys = Vec::new();
                        let mut missing = Vec::new();
                        let mut unique = BTreeSet::new();
                        for (device, package) in devices.iter().zip(packages) {
                            let id = device.as_str().ok_or("INVALID_IDENTITY")?;
                            if !unique.insert(id) { return Err("DUPLICATE_DEVICE"); }
                            let identity = self.state.trusted.get(id).ok_or("UNVERIFIED_DEVICE")?;
                            if !present.contains(&credential(identity)) {
                                keys.push(package.clone()); missing.push(device.clone());
                            }
                        }
                        if keys.is_empty() { return Ok(json!({"no_change":true,"epoch":group.epoch().as_u64()})); }
                        retry["key_packages"] = json!(keys);
                        retry["expected_devices"] = json!(missing);
                    }
                    "remove" => {
                        let identity = self.state.trusted.get(arg(args, "device_id")?).ok_or("UNVERIFIED_DEVICE")?;
                        if !present.contains(&credential(identity)) {
                            return Ok(json!({"no_change":true,"epoch":group.epoch().as_u64()}));
                        }
                    }
                    _ => return Err("INVALID_MEMBERSHIP_COMMAND"),
                }
                self.execute(command, &retry)
            }
            "join" => {
                let id = arg(args, "group_id")?;
                identifier(id)?;
                if self.state.groups.iter().any(|g| g == id) {
                    return Err("GROUP_EXISTS");
                }
                let bytes = decoded(arg(args, "welcome")?, MAX_WIRE)?;
                let message =
                    MlsMessageIn::tls_deserialize_exact(bytes).map_err(|_| "INVALID_WIRE")?;
                let MlsMessageBodyIn::Welcome(welcome) = message.extract() else {
                    return Err("INVALID_WIRE");
                };
                let config = MlsGroupJoinConfig::builder()
                    .use_ratchet_tree_extension(true)
                    .build();
                let staged = StagedWelcome::new_from_welcome(&self.provider, &config, welcome, None)
                    .map_err(|_| "WELCOME_REJECTED")?;
                if staged.group_context().group_id().as_slice() != id.as_bytes() {return Err("GROUP_MISMATCH");}
                let author = staged.welcome_sender().map_err(|_| "WELCOME_REJECTED")?;
                self.verify_key(author.credential(),author.signature_key().as_slice())?;
                let author_account = self.state.trusted.values().find(|d|author.credential().serialized_content()==credential(d)).ok_or("UNVERIFIED_DEVICE")?.account_id.clone();
                let group = staged
                    .into_group(&self.provider)
                    .map_err(|_| "WELCOME_REJECTED")?;
                if group.group_id().as_slice() != id.as_bytes() {
                    return Err("GROUP_MISMATCH");
                }
                self.verify_members(&group)?;
                if !group_policy(&group)?.can_manage(&author_account) { return Err("GROUP_CONTROLLER_REQUIRED"); }
                self.state.groups.push(id.into());
                Ok(json!({"epoch":group.epoch().as_u64()}))
            }
            "send" => {
                let mut group = self.group(arg(args, "group_id")?)?;
                self.verify_members(&group)?;
                group_policy(&group)?;
                if group.pending_commit().is_some() {
                    return Err("COMMIT_PENDING");
                }
                let body = decoded(arg(args, "plaintext")?, 128 * 1024)?;
                let wire = group
                    .create_message(&self.provider, &self.signer, &body)
                    .map_err(|_| "ENCRYPTION_FAILED")?
                    .to_bytes()
                    .map_err(|_| "SERIALIZATION_FAILED")?;
                Ok(json!({"ciphertext":encoded(wire),"epoch":group.epoch().as_u64()}))
            }
            "receive" => {
                let mut group = self.group(arg(args, "group_id")?)?;
                self.verify_members(&group)?;
                let wire = decoded(arg(args, "ciphertext")?, MAX_WIRE)?;
                let message = MlsMessageIn::tls_deserialize_exact(wire)
                    .map_err(|_| "INVALID_WIRE")?
                    .try_into_protocol_message()
                    .map_err(|_| "INVALID_WIRE")?;
                let processed = group
                    .process_message(&self.provider, message)
                    .map_err(|_| "AUTHENTICATION_FAILED")?;
                let sender = self
                    .state
                    .trusted
                    .values()
                    .find(|d| processed.credential().serialized_content() == credential(d))
                    .cloned()
                    .ok_or("UNVERIFIED_DEVICE")?;
                match processed.into_content() {
                    ProcessedMessageContent::ApplicationMessage(message) => Ok(
                        json!({"kind":"message","plaintext":encoded(message.into_bytes()),"sender":sender}),
                    ),
                    ProcessedMessageContent::StagedCommitMessage(commit) => {
                        let policy=group_policy(&group)?;
                        if !policy.can_manage(&sender.account_id) {return Err("GROUP_CONTROLLER_REQUIRED");}
                        let before = self.group(arg(args, "group_id")?)?;
                        // Only an authenticated competing commit can supersede our pending
                        // commit. The host retains its durable intent and rebases it after
                        // this state and incoming cursor have been committed atomically.
                        let superseded = group.pending_commit().is_some();
                        if superseded {
                            if args.get("reconcile_pending").and_then(Value::as_bool) != Some(true) {
                                return Err("COMMIT_PENDING");
                            }
                            group.clear_pending_commit(self.provider.storage()).map_err(|_| "STORAGE_FAILED")?;
                        }
                        group
                            .merge_staged_commit(&self.provider, *commit)
                            .map_err(|_| "COMMIT_FAILED")?;
                        self.verify_members(&group)?;
                        self.verify_policy_transition(&before, &group)?;
                        Ok(json!({"kind":"commit","epoch":group.epoch().as_u64(),"superseded_pending":superseded}))
                    }
                    _ => Err("UNSUPPORTED_MLS_MESSAGE"),
                }
            }
            "remove" => {
                let mut group = self.group(arg(args, "group_id")?)?;
                self.verify_members(&group)?;
                if !group_policy(&group)?.can_manage(&self.state.identity.account_id) {return Err("GROUP_CONTROLLER_REQUIRED");}
                let id = arg(args, "device_id")?;
                if id == self.state.identity.device_id {
                    return Err("SELF_REMOVAL_NOT_SUPPORTED");
                }
                let identity = self.state.trusted.get(id).ok_or("UNVERIFIED_DEVICE")?;
                let index = group
                    .members()
                    .find(|m| m.credential.serialized_content() == credential(identity))
                    .ok_or("MEMBER_NOT_FOUND")?
                    .index;
                let members: Vec<String> = group
                    .members()
                    .filter(|m| m.index != index)
                    .map(|m| {
                        self.state
                            .trusted
                            .values()
                            .find(|d| m.credential.serialized_content() == credential(d))
                            .map(|d| d.device_id.clone())
                            .ok_or("UNVERIFIED_DEVICE")
                    })
                    .collect::<Result<_>>()?;
                let (commit, _, _) = group
                    .remove_members(&self.provider, &self.signer, &[index])
                    .map_err(|_| "COMMIT_FAILED")?;
                Ok(
                    json!({"commit":encoded(commit.to_bytes().map_err(|_| "SERIALIZATION_FAILED")?),"epoch":group.epoch().as_u64(),"members":members}),
                )
            }
            _ => Err("UNKNOWN_COMMAND"),
        }
    }
}

/// Pure transaction boundary: on failure no mutated state is returned.
/// The host serializes calls and CAS-commits the expected revision with exact wire bytes.
pub fn transition(input: &str) -> String {
    fn run(input: &str) -> Result<Value> {
        if input.len() > MAX_STATE {
            return Err("TOO_LARGE");
        }
        let req: Request = serde_json::from_str(input).map_err(|_| "INVALID_REQUEST")?;
        if req.command.starts_with("attachment_") {
            return attachments::execute(&req.command, &req.args);
        }
        if req.command.starts_with("history_") || req.command == "recovery_key" {
            return recovery::execute(&req.command, &req.args);
        }
        let mut device = if req.command == "new_device" {
            if req.state.is_some() {
                return Err("STATE_ALREADY_PRESENT");
            }
            Device::new(arg(&req.args, "account_id")?, arg(&req.args, "device_id")?)?
        } else {
            Device::load(req.state.ok_or("STATE_REQUIRED")?)?
        };
        let result = if req.command == "new_device" {
            json!({"identity":device.state.identity,"fingerprint":fingerprint(&device.state.identity)})
        } else {
            device.execute(&req.command, &req.args)?
        };
        device.save(result)
    }
    match run(input) {
        Ok(result) => result.to_string(),
        Err(code) => json!({"ok":false,"error":code}).to_string(),
    }
}

#[cfg(target_arch = "wasm32")]
#[wasm_bindgen::prelude::wasm_bindgen(js_name = transition)]
pub fn wasm_transition(input: &str) -> String {
    transition(input)
}

#[cfg(test)]
mod tests;
