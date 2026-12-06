//! Each attachment uses an independent random key and nonce. Only ciphertext is
//! uploaded. The descriptor (key, nonce, original name/type) belongs inside MLS.
use crate::{arg, decoded, encoded, identifier, Result};
use aes_gcm::{
    aead::{Aead, KeyInit, Payload},
    Aes256Gcm, Nonce,
};
use serde_json::{json, Value};
use zeroize::Zeroizing;

pub fn execute(command: &str, args: &Value) -> Result<Value> {
    let chat = arg(args, "group_id")?;
    let id = arg(args, "attachment_id")?;
    identifier(chat)?;
    identifier(id)?;
    let aad = format!("mango-attachment-v1:{chat}:{id}");
    // Bounded single-record primitive. Larger files require a separately reviewed streaming format.
    match command {
        "attachment_encrypt" => {
            let plaintext = Zeroizing::new(decoded(arg(args, "plaintext")?, 8 * 1024 * 1024)?);
            let mut key = Zeroizing::new([0u8; 32]);
            let mut nonce = [0u8; 12];
            getrandom::getrandom(key.as_mut()).map_err(|_| "RANDOM_FAILED")?;
            getrandom::getrandom(&mut nonce).map_err(|_| "RANDOM_FAILED")?;
            let cipher =
                Aes256Gcm::new_from_slice(key.as_ref()).map_err(|_| "ENCRYPTION_FAILED")?;
            let ciphertext = cipher
                .encrypt(
                    Nonce::from_slice(&nonce),
                    Payload {
                        msg: &plaintext,
                        aad: aad.as_bytes(),
                    },
                )
                .map_err(|_| "ENCRYPTION_FAILED")?;
            Ok(
                json!({"ok":true,"output":{"ciphertext":encoded(ciphertext),"key":encoded(key.as_ref()),"nonce":encoded(nonce)}}),
            )
        }
        "attachment_decrypt" => {
            let key = Zeroizing::new(decoded(arg(args, "key")?, 32)?);
            let nonce = decoded(arg(args, "nonce")?, 12)?;
            if key.len() != 32 || nonce.len() != 12 {
                return Err("INVALID_ATTACHMENT_KEY");
            }
            let ciphertext = decoded(arg(args, "ciphertext")?, 8 * 1024 * 1024 + 16)?;
            let cipher = Aes256Gcm::new_from_slice(&key).map_err(|_| "INVALID_ATTACHMENT_KEY")?;
            let plaintext = Zeroizing::new(
                cipher
                    .decrypt(
                        Nonce::from_slice(&nonce),
                        Payload {
                            msg: &ciphertext,
                            aad: aad.as_bytes(),
                        },
                    )
                    .map_err(|_| "AUTHENTICATION_FAILED")?,
            );
            Ok(json!({"ok":true,"output":{"plaintext":encoded(plaintext.as_slice())}}))
        }
        _ => Err("UNKNOWN_COMMAND"),
    }
}
