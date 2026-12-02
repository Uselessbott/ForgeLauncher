//! Forge Launcher core engine.
//!
//! All launcher logic that does not require direct Android framework access
//! lives here: persistence (SQLite), the checklist, habits with streaks,
//! recurring reminders, foreground usage accounting, per-application time
//! limits, restriction state, the theme engine and application search.
//!
//! The Kotlin layer is a thin platform shell: it enumerates applications,
//! launches them, schedules alarms, draws the UI and forwards foreground
//! usage samples. Everything else — every decision, every counter, every
//! stored byte — is owned by this crate.

pub mod core;
pub mod productivity;
pub mod storage;
pub mod ui;
pub mod usage;
pub mod util;

use jni::objects::{JClass, JString};
use jni::sys::jstring;
use jni::JNIEnv;
use serde_json::json;

/// Engine version, reported to the Kotlin layer and shown in About.
pub fn engine_version() -> &'static str {
    core::configuration::ENGINE_VERSION
}

fn to_string(env: &mut JNIEnv, value: &JString) -> String {
    env.get_string(value)
        .map(|s| s.to_string_lossy().into_owned())
        .unwrap_or_default()
}

fn to_jstring(env: &mut JNIEnv, value: String) -> jstring {
    match env.new_string(value) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

/// Opens the SQLite database at `db_path` (inside the app's private storage).
#[no_mangle]
pub extern "system" fn Java_dev_forge_launcher_core_ForgeCore_nativeInit(
    mut env: JNIEnv,
    _class: JClass,
    db_path: JString,
) -> jstring {
    let path = to_string(&mut env, &db_path);
    let response = match core::launcher::init(&path) {
        Ok(()) => json!({ "ok": true, "engine": engine_version() }),
        Err(error) => json!({ "ok": false, "error": error }),
    };
    to_jstring(&mut env, response.to_string())
}

/// The single command entry point used by the Kotlin layer.
///
/// Returns a JSON envelope: `{"ok":true,"data":…}` or `{"ok":false,"error":…}`.
#[no_mangle]
pub extern "system" fn Java_dev_forge_launcher_core_ForgeCore_nativeDispatch(
    mut env: JNIEnv,
    _class: JClass,
    action: JString,
    payload: JString,
) -> jstring {
    let action = to_string(&mut env, &action);
    let payload = to_string(&mut env, &payload);
    let out = core::launcher::call(&action, &payload);
    to_jstring(&mut env, out)
}

/// Reports whether the engine has been initialised.
#[no_mangle]
pub extern "system" fn Java_dev_forge_launcher_core_ForgeCore_nativeReady(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    to_jstring(
        &mut env,
        json!({ "ready": core::launcher::is_ready(), "engine": engine_version() }).to_string(),
    )
}

#[cfg(test)]
mod tests {
    #[test]
    fn version_is_reported() {
        assert_eq!(super::engine_version(), "0.1.0");
    }
}
