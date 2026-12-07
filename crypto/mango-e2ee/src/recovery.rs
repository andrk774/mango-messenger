//! Read-only history recovery, deliberately separate from live MLS ratchets.
//! A random 256-bit recovery key is kept by the user, never on the delivery server.
use crate::{arg, decoded, encoded, identifier, Result};
use aes_gcm::{
    aead::{Aead, KeyInit, Payload},
    Aes256Gcm, Nonce,
};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use zeroize::Zeroizing;

const LIMIT: usize = 16 * 1024 * 1024;
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct History {
    version: u32,
    account_id: String,
    records: Vec<Record>,
    #[serde(default)]
    blobs: Option<Vec<Blob>>,
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Blob {
    #[serde(rename = "groupId")]
    group_id: String,
    id: String,
    ciphertext: String,
}
#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct Record {
    id: String,
    group_id: String,
    content: String,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct HistoryPart {
    version: u32,
    account_id: String,
    archive_id: String,
    index: usize,
    records: Vec<Record>,
    blobs: Vec<Blob>,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct HistoryManifest {
    version: u32,
    account_id: String,
    archive_id: String,
    parts: Vec<PartDescriptor>,
    messages: usize,
    files: usize,
}
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct PartDescriptor {
    id: String,
    nonce: String,
    sha256: String,
}
fn validate(bytes: &[u8], account: &str, archive_id: &str) -> Result<()> {
    let version: Value = serde_json::from_slice(bytes).map_err(|_| "INVALID_HISTORY")?;
    if version.get("version").and_then(Value::as_u64) == Some(3) {
        if version.get("parts").is_some() {
            let manifest: HistoryManifest = serde_json::from_slice(bytes).map_err(|_| "INVALID_HISTORY")?;
            if manifest.version != 3 || manifest.account_id != account || manifest.archive_id != archive_id {
                return Err("HISTORY_ACCOUNT_MISMATCH");
            }
            if manifest.parts.is_empty() || manifest.parts.len() > 8192 || manifest.messages > 100_000 || manifest.files > 100_000 {
                return Err("TOO_LARGE");
            }
            for (index, part) in manifest.parts.iter().enumerate() {
                identifier(&part.id)?;
                if part.id != format!("{archive_id}-p-{index}") || decoded(&part.nonce,12)?.len() != 12 || part.sha256.len() != 64 || !part.sha256.bytes().all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b)) {
                    return Err("INVALID_HISTORY");
                }
            }
            return Ok(());
        }
        let part: HistoryPart = serde_json::from_slice(bytes).map_err(|_| "INVALID_HISTORY")?;
        identifier(&part.archive_id)?;
        if part.version != 3 || part.account_id != account || archive_id != format!("{}-p-{}",part.archive_id,part.index) {
            return Err("HISTORY_ACCOUNT_MISMATCH");
        }
        if part.index >= 8192 || part.records.len() > 100 || part.blobs.len() > 1 {
            return Err("TOO_LARGE");
        }
        return validate_rows(&part.records,&part.blobs,false);
    }
    let archive: History = serde_json::from_slice(bytes).map_err(|_| "INVALID_HISTORY")?;
    if !matches!(archive.version, 1 | 2) || archive.account_id != account {
        return Err("HISTORY_ACCOUNT_MISMATCH");
    }
    if (archive.version == 2) != archive.blobs.is_some() {
        return Err("INVALID_HISTORY");
    }
    validate_rows(&archive.records,archive.blobs.as_deref().unwrap_or_default(),true)
}
fn validate_rows(records: &[Record], blobs: &[Blob], require_group: bool) -> Result<()> {
    if records.len() > 100_000 || blobs.len() > 100_000 {
        return Err("TOO_LARGE");
    }
    let mut ids = std::collections::BTreeSet::new();
    for record in records {
        identifier(&record.id)?;
        identifier(&record.group_id)?;
        if !ids.insert((&record.group_id, &record.id)) {
            return Err("DUPLICATE_HISTORY_RECORD");
        }
        if record.content.len() > 256 * 1024 {
            return Err("TOO_LARGE");
        }
    }
    let mut blob_ids = std::collections::BTreeSet::new();
    for blob in blobs {
        identifier(&blob.group_id)?;
        identifier(&blob.id)?;
        if !blob_ids.insert((&blob.group_id, &blob.id)) {
            return Err("DUPLICATE_HISTORY_BLOB");
        }
        if require_group && !records.iter().any(|r| r.group_id == blob.group_id) {
            return Err("INVALID_HISTORY");
        }
        let cipher = decoded(&blob.ciphertext, 8 * 1024 * 1024 + 16)?;
        if cipher.len() < 17 {
            return Err("INVALID_HISTORY");
        }
    }
    Ok(())
}
pub fn execute(command: &str, args: &Value) -> Result<Value> {
    if command == "recovery_key" {
        let mut key = Zeroizing::new([0u8; 32]);
        getrandom::getrandom(key.as_mut()).map_err(|_| "RANDOM_FAILED")?;
        return Ok(json!({"ok":true,"output":{"key":encoded(key.as_ref())}}));
    }
    let account = arg(args, "account_id")?;
    let id = arg(args, "archive_id")?;
    identifier(account)?;
    identifier(id)?;
    let key = Zeroizing::new(decoded(arg(args, "key")?, 32)?);
    if key.len() != 32 {
        return Err("INVALID_RECOVERY_KEY");
    }
    let cipher = Aes256Gcm::new_from_slice(&key).map_err(|_| "INVALID_RECOVERY_KEY")?;
    let aad = format!("mango-readonly-history-v1:{account}:{id}");
    let output = match command {
        "history_encrypt" => {
            let plaintext = Zeroizing::new(decoded(arg(args, "plaintext")?, LIMIT)?);
            validate(&plaintext, account, id)?;
            let mut nonce = [0u8; 12];
            getrandom::getrandom(&mut nonce).map_err(|_| "RANDOM_FAILED")?;
            let encrypted = cipher
                .encrypt(
                    Nonce::from_slice(&nonce),
                    Payload {
                        msg: &plaintext,
                        aad: aad.as_bytes(),
                    },
                )
                .map_err(|_| "ENCRYPTION_FAILED")?;
            json!({"ciphertext":encoded(encrypted),"nonce":encoded(nonce),"version":1})
        }
        "history_decrypt" => {
            let nonce = decoded(arg(args, "nonce")?, 12)?;
            if nonce.len() != 12 {
                return Err("INVALID_RECOVERY_KEY");
            }
            let encrypted = decoded(arg(args, "ciphertext")?, LIMIT + 16)?;
            let plaintext = Zeroizing::new(
                cipher
                    .decrypt(
                        Nonce::from_slice(&nonce),
                        Payload {
                            msg: &encrypted,
                            aad: aad.as_bytes(),
                        },
                    )
                    .map_err(|_| "AUTHENTICATION_FAILED")?,
            );
            validate(&plaintext, account, id)?;
            json!({"plaintext":encoded(plaintext.as_slice()),"read_only":true})
        }
        _ => return Err("UNKNOWN_COMMAND"),
    };
    Ok(json!({"ok":true,"output":output}))
}
