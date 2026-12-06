use jni::{
    objects::{JClass, JString},
    sys::jstring,
    JNIEnv,
};

#[no_mangle]
pub extern "system" fn Java_com_mango_core_security_e2ee_MlsBridge_transition(
    mut env: JNIEnv,
    _class: JClass,
    input: JString,
) -> jstring {
    let result = match env.get_string(&input) {
        Ok(text) => std::panic::catch_unwind(|| crate::transition(&String::from(text)))
            .unwrap_or_else(|_| "{\"ok\":false,\"error\":\"CRYPTO_OPERATION_FAILED\"}".into()),
        Err(_) => "{\"ok\":false,\"error\":\"INVALID_REQUEST\"}".into(),
    };
    match env.new_string(result) {
        Ok(value) => value.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}
