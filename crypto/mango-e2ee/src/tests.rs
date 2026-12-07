use super::*;

fn policy_args(client: &mut Client, group: &str, controller: &str, backups: &[&str]) -> Value {
    let current = client.call("group_info", json!({"group_id":group}));
    json!({"group_id":group,"expected_policy":current["policy"],
        "policy":{"version":2,"controller":controller,"recovery_controllers":backups}})
}

#[test]
fn backup_controller_recovers_group_after_all_primary_devices_are_lost() {
    let (mut phone, mut web, mut backup, mut replacement) = controller_devices();
    let args = policy_args(&mut phone, "race", "alice", &["bob"]);
    let grant = phone.call("set_controllers", args);
    phone.call("commit_accepted",json!({"group_id":"race"}));
    for client in [&mut web, &mut backup] {
        client.call("receive",json!({"group_id":"race","ciphertext":grant["commit"]}));
    }
    backup.restart();
    assert_eq!(backup.call("group_info", json!({"group_id":"race"}))["can_manage"],true);
    // Both primary devices are unavailable. Only the pre-authorized backup runs.
    for device in ["alice-phone", "alice-web"] {
        backup.call("remove",json!({"group_id":"race","device_id":device}));
        backup.call("commit_accepted",json!({"group_id":"race"}));
    }
    let key = replacement.package();
    let welcome = backup.call("add",json!({"group_id":"race","key_packages":[key],"expected_devices":["charlie-phone"]}));
    backup.call("commit_accepted",json!({"group_id":"race"}));
    replacement.call("join",json!({"group_id":"race","welcome":welcome["welcome"]}));
    let transfer = policy_args(&mut backup, "race", "charlie", &["bob"]);
    let wire = backup.call("set_controllers", transfer);
    backup.call("commit_accepted",json!({"group_id":"race"}));
    replacement.call("receive",json!({"group_id":"race","ciphertext":wire["commit"]}));
    let text = replacement.send("race", "recovered without the primary devices");
    assert_eq!(backup.receive("race", &text), "recovered without the primary devices");
    assert_eq!(phone.attempt("receive",json!({"group_id":"race","ciphertext":text}))["ok"],false);
}

#[test]
fn policy_transfer_rejects_unverified_nonmembers_duplicates_and_stale_decisions() {
    let (mut a, mut b) = pair();
    let valid = policy_args(&mut a, "chat-1", "bob", &[]);
    assert_eq!(b.attempt("set_controllers",valid.clone())["error"],"GROUP_CONTROLLER_REQUIRED");
    let mut invalid = valid.clone(); invalid["policy"]["controller"]=json!("charlie");
    assert_eq!(a.attempt("set_controllers",invalid)["error"],"CONTROLLER_MUST_BE_MEMBER");
    let mut invalid = valid.clone(); invalid["policy"]["recovery_controllers"]=json!(["bob"]);
    assert_eq!(a.attempt("set_controllers",invalid)["error"],"INVALID_GROUP_POLICY");
    let mut invalid = valid.clone(); invalid["expected_policy"]["controller"]=json!("bob");
    assert_eq!(a.attempt("set_controllers",invalid)["error"],"GROUP_POLICY_CONFLICT");
    let wire = a.call("set_controllers",valid);
    a.call("commit_accepted",json!({"group_id":"chat-1"}));
    b.call("receive",json!({"group_id":"chat-1","ciphertext":wire["commit"]}));
    assert_eq!(a.call("group_info",json!({"group_id":"chat-1"}))["can_manage"],false);
    let return_control = policy_args(&mut b,"chat-1","alice",&[]);
    assert_eq!(a.attempt("set_controllers",return_control.clone())["error"],"GROUP_CONTROLLER_REQUIRED");
    b.call("set_controllers",return_control);
}

#[test]
fn signed_unauthorized_policy_commit_is_rejected_without_saving_state() {
    let (a, b) = pair();
    let evil = Device::load(serde_json::from_value(b.state.clone()).unwrap()).unwrap();
    let mut group = evil.group("chat-1").unwrap();
    let mut extensions: Vec<_> = group.extensions().iter().filter(|e| e.extension_type()!=ExtensionType::Unknown(POLICY_EXTENSION)).cloned().collect();
    extensions.push(Extension::Unknown(POLICY_EXTENSION,UnknownExtension(serde_json::to_vec(&json!({"version":2,"controller":"bob"})).unwrap())));
    let (wire, _, _) = group.update_group_context_extensions(&evil.provider,Extensions::from_vec(extensions).unwrap(),&evil.signer).unwrap();
    let rejected = a.attempt("receive",json!({"group_id":"chat-1","ciphertext":encoded(wire.to_bytes().unwrap())}));
    assert_eq!(rejected["error"],"GROUP_CONTROLLER_REQUIRED");
    assert!(rejected.get("state").is_none());
}

#[test]
fn concurrent_controller_transfer_cannot_overwrite_authenticated_winner() {
    let (mut a,mut web,mut b,_c) = controller_devices();
    let mut losing = policy_args(&mut web,"race","bob",&[]);
    let winning = policy_args(&mut a,"race","alice",&["bob"]);
    web.call("set_controllers",losing.clone());
    let wire = a.call("set_controllers",winning);
    a.call("commit_accepted",json!({"group_id":"race"}));
    web.call("receive",json!({"group_id":"race","ciphertext":wire["commit"],"reconcile_pending":true}));
    b.call("receive",json!({"group_id":"race","ciphertext":wire["commit"]}));
    losing["membership_command"]=json!("set_controllers");losing["old_epoch"]=json!(1);
    let output = web.call("rebase_membership",losing);
    assert_eq!(output["no_change"],true);assert_eq!(output["policy_conflict"],true);
    assert_eq!(web.call("group_info",json!({"group_id":"race"}))["controller"],"alice");
    let text=web.send("race","the queue can continue");
    assert_eq!(b.receive("race",&text),"the queue can continue");
}

fn controller_devices() -> (Client,Client,Client,Client) {
    let mut a=Client::new("alice","alice-phone");
    let mut web=Client::new("alice","alice-web");
    let mut b=Client::new("bob","bob-phone");
    let mut c=Client::new("charlie","charlie-phone");
    let identities: Vec<_>=[&a,&web,&b,&c].iter().map(|x|(x.identity.clone(),x.fingerprint.clone())).collect();
    for client in [&mut a,&mut web,&mut b,&mut c] {
        for (identity,fingerprint) in &identities {
            client.call("trust_device",json!({"identity":identity,"confirmed_fingerprint":fingerprint}));
        }
    }
    a.call("create",json!({"group_id":"race"}));
    let packages=vec![web.package(),b.package()];
    let wire=a.call("add",json!({"group_id":"race","key_packages":packages}));
    a.call("commit_accepted",json!({"group_id":"race"}));
    for client in [&mut web,&mut b] {client.call("join",json!({"group_id":"race","welcome":wire["welcome"]}));}
    (a,web,b,c)
}

#[test]
fn concurrent_membership_reconciles_authenticated_commit_without_losing_intent() {
    let (mut a,mut web,_b,mut c)=controller_devices();
    let package=c.package();
    let args=json!({"group_id":"race","key_packages":[package],"expected_devices":["charlie-phone"]});
    web.call("add",args.clone());
    let removal=a.call("remove",json!({"group_id":"race","device_id":"bob-phone"}));
    assert_eq!(web.attempt("receive",json!({"group_id":"race","ciphertext":removal["commit"]}))["error"],"COMMIT_PENDING");
    let mut corrupt=decoded(removal["commit"].as_str().unwrap(),MAX_WIRE).unwrap();
    *corrupt.last_mut().unwrap()^=1;
    let failed=web.attempt("receive",json!({"group_id":"race","ciphertext":encoded(corrupt),"reconcile_pending":true}));
    assert_eq!(failed["ok"],false);assert!(failed.get("state").is_none());
    a.call("commit_accepted",json!({"group_id":"race"}));
    let received=web.call("receive",json!({"group_id":"race","ciphertext":removal["commit"],"reconcile_pending":true}));
    assert_eq!(received["superseded_pending"],true);
    web.restart();
    let mut retry=args;retry["old_epoch"]=json!(1);retry["membership_command"]=json!("add");
    let wire=web.call("rebase_membership",retry);
    assert_eq!(wire["epoch"],2);
    web.call("commit_accepted",json!({"group_id":"race"}));
    a.call("receive",json!({"group_id":"race","ciphertext":wire["commit"]}));
    c.call("join",json!({"group_id":"race","welcome":wire["welcome"]}));
    let text=web.send("race","after reconciliation");
    assert_eq!(a.receive("race",&text),"after reconciliation");
    assert_eq!(c.receive("race",&text),"after reconciliation");
    let info=web.call("group_info",json!({"group_id":"race"}));
    assert!(!info["members"].as_array().unwrap().iter().any(|m|m["device_id"]=="bob-phone"));
}

#[test]
fn already_applied_removal_finishes_only_after_authenticated_epoch_change() {
    let (mut a,mut web,_b,_c)=controller_devices();
    let request=json!({"group_id":"race","device_id":"bob-phone"});
    let winner=a.call("remove",request.clone());web.call("remove",request.clone());
    let mut retry=request;retry["old_epoch"]=json!(1);retry["membership_command"]=json!("remove");
    assert_eq!(web.attempt("rebase_membership",retry.clone())["error"],"AUTHENTICATED_EPOCH_REQUIRED");
    web.call("receive",json!({"group_id":"race","ciphertext":winner["commit"],"reconcile_pending":true}));
    let done=web.call("rebase_membership",retry);
    assert_eq!(done["no_change"],true);assert!(done.get("commit").is_none());
    let info=web.call("group_info",json!({"group_id":"race"}));
    assert_eq!(info["epoch"],2);assert_eq!(info["commit_pending"],false);
}

#[test]
fn membership_requires_authenticated_controller_even_when_all_keys_trusted() {
    let (mut a, mut b)=pair();
    let mut c=Client::new("charlie","charlie-phone");
    a.trust(&c);b.trust(&c);c.trust(&a);c.trust(&b);
    let package=c.package();
    assert_eq!(b.attempt("add",json!({"group_id":"chat-1","key_packages":[package]}))["error"],"GROUP_CONTROLLER_REQUIRED");
    assert_eq!(b.attempt("remove",json!({"group_id":"chat-1","device_id":"alice-phone"}))["error"],"GROUP_CONTROLLER_REQUIRED");
    // A malicious member can bypass its own UI and call OpenMLS directly. The
    // other client's receive boundary must still reject its valid MLS signature.
    let evil=Device::load(serde_json::from_value(b.state.clone()).unwrap()).unwrap();
    let mut group=evil.group("chat-1").unwrap();
    let kp=KeyPackageIn::tls_deserialize_exact(decoded(package.as_str().unwrap(),MAX_WIRE).unwrap()).unwrap()
        .validate(evil.provider.crypto(),ProtocolVersion::Mls10).unwrap();
    let (wire,_,_)=group.add_members(&evil.provider,&evil.signer,&[kp]).unwrap();
    let rejected=a.attempt("receive",json!({"group_id":"chat-1","ciphertext":encoded(wire.to_bytes().unwrap())}));
    assert_eq!(rejected["error"],"GROUP_CONTROLLER_REQUIRED");
    assert!(rejected.get("state").is_none());
    assert_eq!(a.call("group_info",json!({"group_id":"chat-1"}))["controller"],"alice");
}

struct Client {
    state: Value,
    identity: Value,
    fingerprint: String,
}
impl Client {
    fn new(account: &str, id: &str) -> Self {
        let response: Value = serde_json::from_str(&transition(
            &json!({"command":"new_device","args":{"account_id":account,"device_id":id}})
                .to_string(),
        ))
        .unwrap();
        assert_eq!(response["ok"], true, "{response}");
        Self {
            state: response["state"].clone(),
            identity: response["output"]["identity"].clone(),
            fingerprint: response["output"]["fingerprint"].as_str().unwrap().into(),
        }
    }
    fn attempt(&self, cmd: &str, args: Value) -> Value {
        serde_json::from_str(&transition(
            &json!({"state":self.state,"command":cmd,"args":args}).to_string(),
        ))
        .unwrap()
    }
    fn call(&mut self, cmd: &str, args: Value) -> Value {
        let response = self.attempt(cmd, args);
        assert_eq!(response["ok"], true, "{cmd}: {response}");
        self.state = response["state"].clone();
        response["output"].clone()
    }
    fn trust(&mut self, other: &Client) {
        self.call(
            "trust_device",
            json!({"identity":other.identity,"confirmed_fingerprint":other.fingerprint}),
        );
    }
    fn package(&mut self) -> Value {
        self.call("key_package", json!({}))["key_package"].clone()
    }
    fn send(&mut self, id: &str, text: &str) -> Value {
        self.call("send", json!({"group_id":id,"plaintext":encoded(text)}))["ciphertext"].clone()
    }
    fn receive(&mut self, id: &str, wire: &Value) -> String {
        let out = self.call("receive", json!({"group_id":id,"ciphertext":wire}));
        String::from_utf8(decoded(out["plaintext"].as_str().unwrap(), 128 * 1024).unwrap()).unwrap()
    }
    fn restart(&mut self) {
        self.state = serde_json::from_slice(&serde_json::to_vec(&self.state).unwrap()).unwrap();
    }
}
fn pair() -> (Client, Client) {
    let mut a = Client::new("alice", "alice-phone");
    let mut b = Client::new("bob", "bob-browser");
    a.trust(&b);
    b.trust(&a);
    a.call("create", json!({"group_id":"chat-1"}));
    let package = b.package();
    let change = a.call("add", json!({"group_id":"chat-1","key_packages":[package]}));
    a.call("commit_accepted", json!({"group_id":"chat-1"}));
    b.call(
        "join",
        json!({"group_id":"chat-1","welcome":change["welcome"]}),
    );
    (a, b)
}

#[test]
fn durable_exchange_with_process_reload_after_every_operation() {
    let (mut a, mut b) = pair();
    let wire = a.send("chat-1", "private after restart");
    a.restart();
    b.restart();
    assert_eq!(b.receive("chat-1", &wire), "private after restart");
    b.restart();
    let reply = b.send("chat-1", "reply");
    assert_eq!(a.receive("chat-1", &reply), "reply");
    assert!(!decoded(wire.as_str().unwrap(), MAX_WIRE)
        .unwrap()
        .windows(21)
        .any(|part| part == b"private after restart"));
}

#[test]
fn replay_and_tampering_fail_without_exposing_mutated_state() {
    let (mut a, mut b) = pair();
    let wire = a.send("chat-1", "one");
    assert_eq!(b.receive("chat-1", &wire), "one");
    let replay = b.attempt("receive", json!({"group_id":"chat-1","ciphertext":wire}));
    assert_eq!(replay["ok"], false);
    assert!(replay.get("state").is_none());
    let wire = a.send("chat-1", "two");
    let mut corrupt = decoded(wire.as_str().unwrap(), MAX_WIRE).unwrap();
    *corrupt.last_mut().unwrap() ^= 1;
    let failure = b.attempt(
        "receive",
        json!({"group_id":"chat-1","ciphertext":encoded(corrupt)}),
    );
    assert_eq!(failure["ok"], false);
    assert!(failure.get("state").is_none());
    assert_eq!(b.receive("chat-1", &wire), "two");
}

#[test]
fn delayed_messages_and_other_group_are_checked() {
    let (mut a, mut b) = pair();
    let first = a.send("chat-1", "first");
    let second = a.send("chat-1", "second");
    assert_eq!(b.receive("chat-1", &second), "second");
    assert_eq!(b.receive("chat-1", &first), "first");
    b.call("create", json!({"group_id":"chat-2"}));
    let wire = a.send("chat-1", "isolated");
    assert_eq!(
        b.attempt("receive", json!({"group_id":"chat-2","ciphertext":wire}))["ok"],
        false
    );
    assert_eq!(b.receive("chat-1", &wire), "isolated");
}

#[test]
fn devices_require_fingerprint_confirmation_and_replacement_is_rejected() {
    let mut a = Client::new("alice", "a");
    let mut b = Client::new("bob", "b");
    assert_eq!(
        a.attempt(
            "trust_device",
            json!({"identity":b.identity,"confirmed_fingerprint":"wrong"})
        )["error"],
        "FINGERPRINT_MISMATCH"
    );
    a.call("create", json!({"group_id":"chat"}));
    let package = b.package();
    assert_eq!(
        a.attempt("add", json!({"group_id":"chat","key_packages":[package]}))["error"],
        "UNVERIFIED_DEVICE"
    );
    a.trust(&b);
    let imposter = Client::new("bob", "b");
    assert_eq!(
        a.attempt(
            "trust_device",
            json!({"identity":imposter.identity,"confirmed_fingerprint":imposter.fingerprint})
        )["error"],
        "IDENTITY_CHANGED"
    );
}

#[test]
fn welcome_is_bound_to_expected_conversation_and_member_keys() {
    let mut a = Client::new("alice", "a");
    let mut b = Client::new("bob", "b");
    a.trust(&b);
    a.call("create", json!({"group_id":"chat"}));
    let package = b.package();
    let change = a.call("add", json!({"group_id":"chat","key_packages":[package]}));
    assert_eq!(
        b.attempt(
            "join",
            json!({"group_id":"different","welcome":change["welcome"]})
        )["error"],
        "GROUP_MISMATCH"
    );
    assert_eq!(
        b.attempt(
            "join",
            json!({"group_id":"chat","welcome":change["welcome"]})
        )["error"],
        "UNVERIFIED_DEVICE"
    );
    b.trust(&a);
    b.call(
        "join",
        json!({"group_id":"chat","welcome":change["welcome"]}),
    );
}

#[test]
fn no_application_sending_while_membership_commit_is_unacknowledged() {
    let (mut a, mut b) = pair();
    let mut c = Client::new("carol", "c");
    a.trust(&c);
    b.trust(&c);
    c.trust(&a);
    c.trust(&b);
    let package = c.package();
    a.call("add", json!({"group_id":"chat-1","key_packages":[package]}));
    a.restart();
    assert_eq!(
        a.attempt(
            "send",
            json!({"group_id":"chat-1","plaintext":encoded("blocked")})
        )["error"],
        "COMMIT_PENDING"
    );
}

#[test]
fn removed_device_cannot_decrypt_new_epoch() {
    let (mut a, mut b) = pair();
    let mut c = Client::new("carol", "c");
    a.trust(&c);
    b.trust(&c);
    c.trust(&a);
    c.trust(&b);
    let package = c.package();
    let add = a.call("add", json!({"group_id":"chat-1","key_packages":[package]}));
    a.call("commit_accepted", json!({"group_id":"chat-1"}));
    b.call(
        "receive",
        json!({"group_id":"chat-1","ciphertext":add["commit"]}),
    );
    c.call(
        "join",
        json!({"group_id":"chat-1","welcome":add["welcome"]}),
    );
    let old = a.send("chat-1", "all three");
    assert_eq!(c.receive("chat-1", &old), "all three");
    let removal = a.call("remove", json!({"group_id":"chat-1","device_id":"c"}));
    a.call("commit_accepted", json!({"group_id":"chat-1"}));
    b.call(
        "receive",
        json!({"group_id":"chat-1","ciphertext":removal["commit"]}),
    );
    let new = a.send("chat-1", "only current members");
    assert_eq!(b.receive("chat-1", &new), "only current members");
    assert_eq!(
        c.attempt("receive", json!({"group_id":"chat-1","ciphertext":new}))["ok"],
        false
    );
}

#[test]
fn earlier_peer_message_is_consumed_before_our_pending_commit_merges() {
    let (mut a, mut b) = pair();
    let mut c = Client::new("carol", "c");
    a.trust(&c);
    b.trust(&c);
    c.trust(&a);
    c.trust(&b);
    let earlier = b.send("chat-1", "sent before membership changed");
    let package = c.package();
    let add = a.call("add", json!({"group_id":"chat-1","key_packages":[package]}));
    a.restart();
    assert_eq!(
        a.receive("chat-1", &earlier),
        "sent before membership changed"
    );
    a.call("commit_accepted", json!({"group_id":"chat-1"}));
    b.call(
        "receive",
        json!({"group_id":"chat-1","ciphertext":add["commit"]}),
    );
    c.call(
        "join",
        json!({"group_id":"chat-1","welcome":add["welcome"]}),
    );
    let current = a.send("chat-1", "current epoch");
    assert_eq!(b.receive("chat-1", &current), "current epoch");
    assert_eq!(c.receive("chat-1", &current), "current epoch");
}

#[test]
fn unverified_member_commit_is_rejected_transactionally() {
    let (mut a, mut b) = pair();
    let mut c = Client::new("carol", "c");
    a.trust(&c);
    let package = c.package();
    let change = a.call("add", json!({"group_id":"chat-1","key_packages":[package]}));
    let denied = b.attempt(
        "receive",
        json!({"group_id":"chat-1","ciphertext":change["commit"]}),
    );
    assert_eq!(denied["error"], "UNVERIFIED_DEVICE");
    assert!(denied.get("state").is_none());
    b.trust(&c);
    b.call(
        "receive",
        json!({"group_id":"chat-1","ciphertext":change["commit"]}),
    );
}

#[test]
fn private_state_cannot_be_rebound_to_another_account() {
    let (mut a, _) = pair();
    a.state["identity"]["account_id"] = json!("mallory");
    assert_eq!(
        a.attempt("identity", json!({}))["error"],
        "IDENTITY_MISMATCH"
    );
}

#[test]
fn unknown_versions_and_plaintext_wire_fail_closed() {
    let (a, mut b) = pair();
    assert_eq!(
        b.attempt(
            "receive",
            json!({"group_id":"chat-1","ciphertext":encoded("ordinary plaintext")})
        )["ok"],
        false
    );
    b.state["version"] = json!(999);
    assert_eq!(
        b.attempt("identity", json!({}))["error"],
        "UNSUPPORTED_STATE"
    );
    assert_eq!(a.attempt("unknown", json!({}))["error"], "UNKNOWN_COMMAND");
}

#[test]
fn duplicate_device_leaves_are_rejected() {
    let (mut a, mut b) = pair();
    let package = b.package();
    assert_eq!(
        a.attempt("add", json!({"group_id":"chat-1","key_packages":[package]}))["error"],
        "DUPLICATE_DEVICE"
    );
    let mut c = Client::new("carol", "c");
    a.trust(&c);
    let package = c.package();
    assert_eq!(
        a.attempt(
            "add",
            json!({"group_id":"chat-1","key_packages":[package,package]})
        )["error"],
        "DUPLICATE_DEVICE"
    );
    let wire = a.send("chat-1", "still usable");
    assert_eq!(b.receive("chat-1", &wire), "still usable");
}

#[test]
fn attachment_authentication_keys_and_context_binding() {
    fn call(cmd: &str, args: Value) -> Value {
        serde_json::from_str(&transition(&json!({"command":cmd,"args":args}).to_string())).unwrap()
    }
    let one = call(
        "attachment_encrypt",
        json!({"group_id":"chat","attachment_id":"file","plaintext":encoded("voice file bytes")}),
    );
    assert_eq!(one["ok"], true);
    let out = &one["output"];
    let args = json!({"group_id":"chat","attachment_id":"file","ciphertext":out["ciphertext"],"key":out["key"],"nonce":out["nonce"]});
    assert_eq!(
        call("attachment_decrypt", args.clone())["output"]["plaintext"],
        encoded("voice file bytes")
    );
    for (field, value) in [
        ("group_id", json!("other")),
        ("attachment_id", json!("other")),
        ("key", json!(encoded([0u8; 32]))),
    ] {
        let mut altered = args.clone();
        altered[field] = value;
        assert_eq!(
            call("attachment_decrypt", altered)["error"],
            "AUTHENTICATION_FAILED"
        );
    }
    let mut altered = args.clone();
    let mut blob = decoded(out["ciphertext"].as_str().unwrap(), 1024).unwrap();
    blob[0] ^= 1;
    altered["ciphertext"] = json!(encoded(blob));
    assert_eq!(
        call("attachment_decrypt", altered)["error"],
        "AUTHENTICATION_FAILED"
    );
    let two = call(
        "attachment_encrypt",
        json!({"group_id":"chat","attachment_id":"file","plaintext":encoded("voice file bytes")}),
    );
    assert_ne!(one["output"]["key"], two["output"]["key"]);
}

#[test]
fn recovery_restores_only_readonly_history_not_a_sending_ratchet() {
    fn call(cmd: &str, args: Value) -> Value {
        serde_json::from_str(&transition(&json!({"command":cmd,"args":args}).to_string())).unwrap()
    }
    let key = call("recovery_key", json!({}))["output"]["key"].clone();
    let history=json!({"version":1,"account_id":"alice","records":[{"id":"old-1","group_id":"chat","content":"message and encrypted attachment descriptor"}]}).to_string();
    let encrypted = call(
        "history_encrypt",
        json!({"account_id":"alice","archive_id":"backup-1","key":key,"plaintext":encoded(&history)}),
    );
    assert_eq!(encrypted["ok"], true);
    let args = json!({"account_id":"alice","archive_id":"backup-1","key":key,"ciphertext":encrypted["output"]["ciphertext"],"nonce":encrypted["output"]["nonce"]});
    let recovered = call("history_decrypt", args.clone());
    assert_eq!(recovered["output"]["read_only"], true);
    assert_eq!(recovered["output"]["plaintext"], encoded(&history));
    assert!(recovered.get("state").is_none());
    for field in ["account_id", "archive_id"] {
        let mut wrong = args.clone();
        wrong[field] = json!("different");
        assert_eq!(
            call("history_decrypt", wrong)["error"],
            "AUTHENTICATION_FAILED"
        );
    }
    let mut wrong = args;
    wrong["key"] = json!(encoded([0u8; 32]));
    assert_eq!(
        call("history_decrypt", wrong)["error"],
        "AUTHENTICATION_FAILED"
    );
    let (a, _) = pair();
    assert_eq!(
        call(
            "history_encrypt",
            json!({"account_id":"alice","archive_id":"backup-2","key":key,"plaintext":encoded(a.state.to_string())})
        )["error"],
        "INVALID_HISTORY"
    );
}

#[test]
fn recovery_v3_binds_parts_to_archive_and_rejects_sending_state() {
    fn call(cmd: &str, args: Value) -> Value {
        serde_json::from_str(&transition(&json!({"command":cmd,"args":args}).to_string())).unwrap()
    }
    let key=call("recovery_key",json!({}))["output"]["key"].clone();
    let seal=|id:&str,value:&Value|call("history_encrypt",json!({"account_id":"alice","archive_id":id,"key":key,"plaintext":encoded(value.to_string())}));
    let part=json!({"version":3,"account_id":"alice","archive_id":"backup","index":0,"records":[{"id":"m","group_id":"chat","content":"read-only"}],"blobs":[]});
    let encrypted=seal("backup-p-0",&part);assert_eq!(encrypted["ok"],true);
    let restored=call("history_decrypt",json!({"account_id":"alice","archive_id":"backup-p-0","key":key,"nonce":encrypted["output"]["nonce"],"ciphertext":encrypted["output"]["ciphertext"]}));
    assert_eq!(restored["output"]["plaintext"],encoded(part.to_string()));assert!(restored.get("state").is_none());
    assert_eq!(seal("other-p-0",&part)["error"],"HISTORY_ACCOUNT_MISMATCH");
    let mut changed=part.clone();changed["index"]=json!(1);
    assert_eq!(seal("backup-p-0",&changed)["error"],"HISTORY_ACCOUNT_MISMATCH");
    let mut state=part.clone();state["private_state"]=json!("must never export ratchet");
    assert_eq!(seal("backup-p-0",&state)["error"],"INVALID_HISTORY");
    let manifest=json!({"version":3,"account_id":"alice","archive_id":"backup","messages":1,"files":0,"parts":[{"id":"backup-p-0","nonce":encrypted["output"]["nonce"],"sha256":"a".repeat(64)}]});
    assert_eq!(seal("backup",&manifest)["ok"],true);
    let mut missing=manifest.clone();missing["parts"]=json!([]);
    assert_eq!(seal("backup",&missing)["error"],"TOO_LARGE");
    let mut reordered=manifest.clone();reordered["parts"][0]["id"]=json!("backup-p-1");
    assert_eq!(seal("backup",&reordered)["error"],"INVALID_HISTORY");
}

#[test]
fn recovery_v2_preserves_ciphertext_and_rejects_ambiguous_blobs() {
    fn call(cmd: &str, args: Value) -> Value {
        serde_json::from_str(&transition(&json!({"command":cmd,"args":args}).to_string())).unwrap()
    }
    let key = call("recovery_key", json!({}))["output"]["key"].clone();
    let blob = json!({"groupId":"chat","id":"file","ciphertext":encoded([7u8;32])});
    let mut history = json!({"version":2,"account_id":"alice","records":[{"id":"m","group_id":"chat","content":"read-only data"}],"blobs":[blob.clone()]});
    let seal = |value:&Value| call("history_encrypt",json!({"account_id":"alice","archive_id":"archive","key":key,"plaintext":encoded(value.to_string())}));
    let encrypted = seal(&history);
    assert_eq!(encrypted["ok"],true);
    let restored=call("history_decrypt",json!({"account_id":"alice","archive_id":"archive","key":key,"ciphertext":encrypted["output"]["ciphertext"],"nonce":encrypted["output"]["nonce"]}));
    assert_eq!(restored["output"]["plaintext"],encoded(history.to_string()));
    assert!(restored.get("state").is_none());
    history["blobs"]=json!([blob.clone(),blob]);
    assert_eq!(seal(&history)["error"],"DUPLICATE_HISTORY_BLOB");
    history["blobs"]=json!([]);history["version"]=json!(1);
    assert_eq!(seal(&history)["error"],"INVALID_HISTORY");
}
