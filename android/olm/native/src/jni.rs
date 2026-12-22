//! The only unsafe code: one native function that passes framed bytes in and out.
use crate::*;
use jni_sys::{JNIEnv, jbyteArray, jclass, jint};
use std::panic::{AssertUnwindSafe, catch_unwind};
use zeroize::{Zeroize, Zeroizing};

/// Frame: repeated [length: u32 big-endian][bytes].
fn split(mut b: &[u8]) -> Res<Vec<&[u8]>> {
    let mut out = Vec::new();
    while !b.is_empty() {
        let (n, r) = b.split_first_chunk::<4>().ok_or(Fault::Invalid("frame"))?;
        let n = u32::from_be_bytes(*n) as usize;
        if r.len() < n { return Err(Fault::Invalid("frame")); }
        out.push(&r[..n]);
        b = &r[n..];
    }
    Ok(out)
}
struct Out(Zeroizing<Vec<u8>>);
impl Out {
    fn add(&mut self, b: &[u8]) -> &mut Self {
        // Grow by hand so that no copy with key material is left behind unwiped.
        if self.0.capacity() < self.0.len() + b.len() + 4 {
            let mut v = Zeroizing::new(Vec::with_capacity((self.0.len() + b.len() + 4) * 2));
            v.extend_from_slice(&self.0);
            self.0 = v;
        }
        self.0.extend_from_slice(&(b.len() as u32).to_be_bytes());
        self.0.extend_from_slice(b);
        self
    }
    fn keys(&mut self, k: &Keys) {
        self.add(&(k.fallback.len() as u32).to_be_bytes());
        for x in k.fallback.iter().chain(&k.one_time) { self.add(&x.id).add(&x.data); }
    }
}
fn purpose(b: &[u8]) -> Purpose { if b == [1] { Purpose::Fallback } else { Purpose::OneTime } }
fn number(b: &[u8]) -> Res<usize> { b.try_into().map(|x| u32::from_be_bytes(x) as usize).map_err(|_| Fault::Invalid("number")) }

pub fn run(op: i32, input: &[u8]) -> Res<Zeroizing<Vec<u8>>> {
    let a = split(input)?;
    let mut out = Out(Zeroizing::new(Vec::new()));
    match (op, a.as_slice()) {
        (0, []) => { out.add(VERSION.as_bytes()); }
        (1, [n]) => { let (s, id, k) = account_new(number(n)?)?; out.add(&s).add(&id).keys(&k); }
        (2, [s, n, rotate]) => { let (s, k) = account_more(s, number(n)?, *rotate == [1])?; out.add(&s).keys(&k); }
        (3, [s]) => { out.add(&*account_published(s)?); }
        (4, [acc, id, p, key]) => { out.add(&*session_start(acc, id, purpose(p), key)?); }
        (5, [s, plain]) => { let (s, t, c) = encrypt(s, plain)?; out.add(&s).add(&[t]).add(&c); }
        (6, [acc, id, t, c, sessions @ ..]) => {
            let o = decrypt(acc, id, *t.first().ok_or(Fault::Invalid("type"))?, c, sessions)?;
            out.add(o.account.as_ref().map_or(&[], |x| x.as_slice())).add(&o.plain);
            for s in &o.sessions { out.add(s); }
        }
        (7, [id]) => { out.add(fingerprint(id)?.as_bytes()); }
        _ => return Err(Fault::Invalid("operation")),
    }
    Ok(out.0)
}

/// Returns [status][payload]. Status: 0 done, 1 untrusted, 2 cannot decrypt, 3 invalid. Never unwinds into Java.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_com_mehar_chat_olm_OlmNative_call(env: *mut JNIEnv, _c: jclass, op: jint, input: jbyteArray) -> jbyteArray {
    let r = catch_unwind(AssertUnwindSafe(|| {
        if env.is_null() || input.is_null() { return std::ptr::null_mut(); }
        // SAFETY: the JVM passes a valid env for this thread and a live byte array; lengths come from the JVM itself.
        unsafe {
            let f = &**env;
            let (Some(len), Some(get), Some(new), Some(set)) = (f.GetArrayLength, f.GetByteArrayRegion, f.NewByteArray, f.SetByteArrayRegion) else { return std::ptr::null_mut() };
            let n = len(env, input);
            let mut buf = Zeroizing::new(vec![0u8; n as usize]);
            get(env, input, 0, n, buf.as_mut_ptr().cast());
            let (code, mut body) = match catch_unwind(AssertUnwindSafe(|| run(op, &buf))) {
                Ok(Ok(v)) => (0u8, v),
                Ok(Err(Fault::Untrusted(m))) => (1, Zeroizing::new(m.as_bytes().to_vec())),
                Ok(Err(Fault::CannotDecrypt(m))) => (2, Zeroizing::new(m.as_bytes().to_vec())),
                Ok(Err(Fault::Invalid(m))) => (3, Zeroizing::new(m.as_bytes().to_vec())),
                Err(_) => (3, Zeroizing::new(b"internal error".to_vec())),
            };
            let Ok(total) = jint::try_from(body.len() + 1) else { return std::ptr::null_mut() };
            let out = new(env, total);
            if !out.is_null() {
                set(env, out, 0, 1, (&raw const code).cast());
                set(env, out, 1, total - 1, body.as_ptr().cast());
            }
            body.zeroize();
            out
        }
    }));
    r.unwrap_or(std::ptr::null_mut())
}
