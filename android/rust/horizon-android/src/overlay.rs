//! Android external Rusty Droid overlay JNI bridge:
//! receives live touch-layout reload requests, F1–F12 function keys, and F3 debug combos from
//! `GameActivity` / `RustyOverlay`, and lets the in-game touch Settings button open the overlay.

use crate::java;
use horizon_client::android_overlay::{self as overlay, OverlayEvent};
use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jchar};
use jni::{JNIEnv, NativeMethod};

pub fn start() {
    let registered = java::activity(|env, activity| {
        let class = env.get_object_class(activity)?;
        let methods = [
            NativeMethod {
                name: "reloadTouch".into(),
                sig: "()V".into(),
                fn_ptr: reload_touch as *mut std::ffi::c_void,
            },
            NativeMethod {
                name: "sendKey".into(),
                sig: "(Ljava/lang/String;Z)V".into(),
                fn_ptr: send_key as *mut std::ffi::c_void,
            },
            NativeMethod {
                name: "sendF3Combo".into(),
                sig: "(C)V".into(),
                fn_ptr: send_f3_combo as *mut std::ffi::c_void,
            },
        ];
        env.register_native_methods(&class, &methods)
    });
    if registered.is_some() {
        overlay::on_open_menu(|| {
            java::activity(|env, activity| {
                env.call_method(activity, "openRustyMenu", "()V", &[])?.v()
            });
        });
    }
}

extern "system" fn reload_touch(_: JNIEnv, _: JClass) {
    overlay::push(OverlayEvent::ReloadTouch);
}

extern "system" fn send_key(mut env: JNIEnv, _: JClass, token: JString, down: jboolean) {
    if let Ok(text) = env.get_string(&token) {
        let token: String = text.into();
        if !token.is_empty() {
            overlay::push(OverlayEvent::Key {
                token,
                down: down != 0,
            });
        }
    }
}

extern "system" fn send_f3_combo(_: JNIEnv, _: JClass, ch: jchar) {
    if let Some(c) = char::from_u32(u32::from(ch)) {
        overlay::push(OverlayEvent::F3Combo(c));
    }
}
