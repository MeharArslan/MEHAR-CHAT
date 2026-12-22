//! What a dishonest server or a hostile user could try. Runs against the same code that ships.
use mehar_olm::*;
use vodozemac::olm::{Account, OlmMessage, SessionConfig, SessionCreationError};
use vodozemac::{Curve25519PublicKey, Curve25519SecretKey};

struct P { acc: Vec<u8>, id: Vec<u8>, otk: Vec<Vec<u8>>, fb: Vec<u8> }
fn person() -> P {
    let (s, id, k) = account_new(5).unwrap();
    P { acc: s.to_vec(), id, otk: k.one_time.into_iter().map(|x| x.data).collect(), fb: k.fallback.into_iter().next().unwrap().data }
}
fn refs(v: &[Vec<u8>]) -> Vec<&[u8]> { v.iter().map(|x| x.as_slice()).collect() }
/// Identity bytes for any Curve25519 value, correctly signed by whoever makes it: the strongest an attacker can do.
fn signed_identity(a: &Account, curve: &[u8; 32]) -> Vec<u8> {
    let sig = a.sign([b"mehar-chat/1/identity\0".as_slice(), curve].concat()).to_bytes();
    [&[1u8][..], a.ed25519_key().as_bytes(), curve, &sig].concat()
}
fn signed_key(a: &Account, curve: &[u8], tag: &[u8], key: &[u8; 32]) -> Vec<u8> { [&[1u8][..], key, &a.sign([tag, curve, key].concat()).to_bytes()].concat() }

/// Every X25519 input whose result is always zero, including the forms that only differ after reduction.
fn low_order() -> Vec<[u8; 32]> {
    let hex = |h: &str| -> [u8; 32] { (0..32).map(|i| u8::from_str_radix(&h[i * 2..i * 2 + 2], 16).unwrap()).collect::<Vec<_>>().try_into().unwrap() };
    let mut l: Vec<[u8; 32]> = [
        "0000000000000000000000000000000000000000000000000000000000000000", "0100000000000000000000000000000000000000000000000000000000000000",
        "e0eb7a7c3b41b8ae1656e3faf19fc46ada098deb9c32b1fd866205165f49b800", "5f9c95bca3508c24b1d0b1559c83ef5b04445cc4581c8e86d8224eddd09f1157",
        "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f", "edffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
        "eeffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f"].map(hex).to_vec();
    for i in 0..l.len() { let mut x = l[i]; x[31] |= 0x80; l.push(x); }
    l
}

#[test]
fn conversation_both_ways() {
    let (a, mut b) = (person(), person());
    let mut sa = session_start(&a.acc, &b.id, Purpose::OneTime, &b.otk[0]).unwrap().to_vec();
    let (n, t, c) = encrypt(&sa, "سلام".as_bytes()).unwrap(); sa = n.to_vec();
    assert_eq!(t, 0);
    assert!(!c.windows(8).any(|w| w == "سلام".as_bytes()));
    let o = decrypt(&b.acc, &a.id, t, &c, &[]).unwrap();
    assert_eq!(&*o.plain, "سلام".as_bytes()); b.acc = o.account.unwrap().to_vec();
    let sb = o.sessions[0].to_vec();
    let (sb, t, c) = encrypt(&sb, b"jawab").unwrap();
    let o = decrypt(&a.acc, &b.id, t, &c, &[&sa]).unwrap(); assert_eq!(&*o.plain, b"jawab"); assert!(o.account.is_none());
    let (_, t, c) = encrypt(&o.sessions[0], b"2").unwrap(); assert_eq!(t, 1);
    assert_eq!(&*decrypt(&b.acc, &a.id, t, &c, &[&sb]).unwrap().plain, b"2");
    // A copy of the server's data, and even the sender's own later state, opens nothing.
    assert!(decrypt(&a.acc, &b.id, t, &c, &[&o.sessions[0]]).is_err());
}

#[test]
fn all_zero_x25519_is_refused_when_starting() {
    let (a, evil) = (person(), Account::new());
    let good = Curve25519PublicKey::from(&Curve25519SecretKey::new()).to_bytes();
    for p in low_order() {
        // attacker's identity is a bad point
        let id = signed_identity(&evil, &p);
        let why = if p[31] & 0x80 == 0 { "insecure public key" } else { "identity key" };
        assert_eq!(session_start(&a.acc, &id, Purpose::OneTime, &signed_key(&evil, &p, b"mehar-chat/1/one-time\0", &good)).unwrap_err(), Fault::Untrusted(why));
        // attacker's one-time key is a bad point
        let id = signed_identity(&evil, &evil.curve25519_key().to_bytes());
        assert_eq!(session_start(&a.acc, &id, Purpose::OneTime, &signed_key(&evil, evil.curve25519_key().as_bytes(), b"mehar-chat/1/one-time\0", &p)).unwrap_err(), Fault::Untrusted("insecure public key"));
        // the raw primitive as well
        assert!(Curve25519SecretKey::new().diffie_hellman(&Curve25519PublicKey::from_bytes(p)).is_none());
    }
}

#[test]
fn all_zero_x25519_is_refused_when_receiving() {
    let mut bob = Account::new(); bob.generate_one_time_keys(1);
    let otk = *bob.one_time_keys().values().next().unwrap();
    let real = Account::new();
    let mut s = real.create_outbound_session(SessionConfig::version_1(), bob.curve25519_key(), otk).unwrap();
    let OlmMessage::PreKey(m) = s.encrypt("x").unwrap() else { panic!() };
    let raw = m.to_bytes();
    let at = |k: &[u8]| raw.windows(32).position(|w| w == k).unwrap();
    let (ib, bb) = (at(real.curve25519_key().as_bytes()), at(m.base_key().as_bytes()));
    for p in low_order() {
        for (both, places) in [(true, vec![ib, bb]), (false, vec![bb]), (false, vec![ib])] {
            let mut x = raw.clone();
            for q in &places { x[*q..*q + 32].copy_from_slice(&p); }
            let msg = vodozemac::olm::PreKeyMessage::from_bytes(&x).unwrap();
            let r = bob.create_inbound_session(SessionConfig::version_1(), msg.identity_key(), &msg);
            assert!(matches!(r, Err(SessionCreationError::NonContributoryKey)), "both={both} {:?}", r.err());
            // and through our own entry point
            let evil = Account::new();
            let acc = serde_json::to_vec(&bob.pickle()).unwrap();
            assert!(decrypt(&acc, &signed_identity(&evil, &msg.identity_key().to_bytes()), 0, &x, &[]).is_err());
        }
    }
}

#[test]
fn forged_or_moved_keys_are_refused() {
    let (a, b, x) = (person(), person(), person());
    let go = |id: &[u8], p, k: &[u8]| session_start(&a.acc, id, p, k);
    assert!(go(&b.id, Purpose::Fallback, &b.fb).is_ok());
    assert_eq!(go(&b.id, Purpose::OneTime, &x.otk[0]).unwrap_err(), Fault::Untrusted("signature")); // another person's key
    assert_eq!(go(&b.id, Purpose::OneTime, &b.fb).unwrap_err(), Fault::Untrusted("signature")); // reusable key passed off as one-time
    assert_eq!(go(&b.id, Purpose::Fallback, &b.otk[0]).unwrap_err(), Fault::Untrusted("signature"));
    let mut mixed = b.id.clone(); mixed[33..65].copy_from_slice(&x.id[33..65]); // swapped encryption key
    assert_eq!(go(&mixed, Purpose::OneTime, &b.otk[0]).unwrap_err(), Fault::Untrusted("signature"));
    for i in 0..b.id.len() { let mut y = b.id.clone(); y[i] ^= 1; assert!(go(&y, Purpose::OneTime, &b.otk[0]).is_err(), "identity byte {i}"); }
    for i in 0..b.otk[0].len() { let mut y = b.otk[0].clone(); y[i] ^= 1; assert!(go(&b.id, Purpose::OneTime, &y).is_err(), "key byte {i}"); }
    // weak Ed25519 keys that would accept almost any signature
    for w in low_order() { let mut y = b.id.clone(); y[1..33].copy_from_slice(&w); for z in &mut y[65..] { *z = 0; } y[65] = 1; assert!(go(&y, Purpose::OneTime, &b.otk[0]).is_err()); }
    for bad in [&b""[..], &[1], &[0; 129], &[255; 129], &[1; 500]] { assert!(go(bad, Purpose::OneTime, &b.otk[0]).is_err()); assert!(go(&b.id, Purpose::OneTime, bad).is_err()); assert!(fingerprint(bad).is_err()); }
}

#[test]
fn every_changed_byte_breaks_the_message() {
    let (a, b) = (person(), person());
    let s = session_start(&a.acc, &b.id, Purpose::OneTime, &b.otk[0]).unwrap();
    let (s, t, c) = encrypt(&s, b"100 rupay").unwrap();
    for i in 0..c.len() { for bit in (0..8).map(|b| 1 << b) { let mut x = c.clone(); x[i] ^= bit;
        if let Ok(o) = decrypt(&b.acc, &a.id, t, &x, &[]) { panic!("byte {i} accepted: {:?}", &*o.plain) } } }
    let o = decrypt(&b.acc, &a.id, t, &c, &[]).unwrap();
    assert_eq!(decrypt(o.account.as_ref().unwrap(), &a.id, t, &c, &[&o.sessions[0]]).err(), Some(Fault::CannotDecrypt("message already used or damaged"))); // replay
    let (_, t2, c2) = encrypt(&s, b"next").unwrap();
    for n in 0..c2.len() { assert!(decrypt(&b.acc, &a.id, t2, &c2[..n], &[&o.sessions[0]]).is_err()); }
    assert!(decrypt(&b.acc, &a.id, 9, &c2, &[&o.sessions[0]]).is_err());
}

#[test]
fn a_message_cannot_be_credited_to_someone_else() {
    let (a, b, x) = (person(), person(), person());
    let s = session_start(&a.acc, &b.id, Purpose::OneTime, &b.otk[0]).unwrap();
    let (_, t, c) = encrypt(&s, b"hi").unwrap();
    assert!(decrypt(&b.acc, &x.id, t, &c, &[]).is_err()); // server says it came from x
    assert!(decrypt(&x.acc, &a.id, t, &c, &[]).is_err()); // server delivers it to x
    // x claims a's encryption key under its own signature: the handshake fits, the names inside do not
    let evil = Account::new(); let id = signed_identity(&evil, a.id[33..65].try_into().unwrap());
    assert_eq!(decrypt(&b.acc, &id, t, &c, &[]).err(), Some(Fault::Untrusted("message names another person")));
    let o = decrypt(&b.acc, &a.id, t, &c, &[]).unwrap();
    assert_eq!(decrypt(&b.acc, &x.id, t, &c, &[&o.sessions[0]]).err(), Some(Fault::Untrusted("session belongs to another identity")));
}

#[test]
fn out_of_order_lost_and_simultaneous() {
    let (a, b) = (person(), person());
    let mut s = session_start(&a.acc, &b.id, Purpose::OneTime, &b.otk[0]).unwrap().to_vec();
    let mut l = vec![]; for i in 0..20u8 { let (n, t, c) = encrypt(&s, &[i]).unwrap(); s = n.to_vec(); l.push((t, c)); }
    let (mut acc, mut ss) = (b.acc.clone(), Vec::<Vec<u8>>::new());
    for i in [3usize, 0, 19, 7, 1] { let o = decrypt(&acc, &a.id, l[i].0, &l[i].1, &refs(&ss)).unwrap(); assert_eq!(*o.plain, vec![i as u8]); if let Some(x) = o.account { acc = x.to_vec(); } ss = o.sessions.iter().map(|x| x.to_vec()).collect(); }
    assert_eq!(ss.len(), 1);
    // both start at the same moment
    let (a, b) = (person(), person());
    let (sa, ta, ca) = encrypt(&session_start(&a.acc, &b.id, Purpose::OneTime, &b.otk[1]).unwrap(), b"a").unwrap();
    let (sb, tb, cb) = encrypt(&session_start(&b.acc, &a.id, Purpose::OneTime, &a.otk[1]).unwrap(), b"b").unwrap();
    let oa = decrypt(&a.acc, &b.id, tb, &cb, &[&sa]).unwrap(); let ob = decrypt(&b.acc, &a.id, ta, &ca, &[&sb]).unwrap();
    assert_eq!((&*oa.plain, &*ob.plain, oa.sessions.len()), (&b"b".to_vec(), &b"a".to_vec(), 2));
    let (_, t, c) = encrypt(&oa.sessions[0], b"after").unwrap();
    assert_eq!(&*decrypt(ob.account.as_ref().unwrap(), &a.id, t, &c, &ob.sessions.iter().map(|x| x.as_slice()).collect::<Vec<_>>()).unwrap().plain, b"after");
}

#[test]
fn unconfirmed_keys_are_offered_again_not_replaced() {
    let (s, _, k) = account_new(5).unwrap(); let ids = |k: &Keys| { let mut v: Vec<_> = k.one_time.iter().chain(&k.fallback).map(|x| x.id.clone()).collect(); v.sort(); v };
    let (s2, k2) = account_more(&s, 5, true).unwrap(); assert_eq!(ids(&k), ids(&k2));
    let s3 = account_published(&s2).unwrap(); let (_, k3) = account_more(&s3, 3, false).unwrap(); assert_eq!((k3.one_time.len(), k3.fallback.len()), (3, 0));
    let (_, k4) = account_more(&s3, 0, true).unwrap(); assert_eq!((k4.one_time.len(), k4.fallback.len()), (0, 1));
}

#[test]
fn nonsense_from_outside_never_panics() {
    let mut r = 1u64; let mut next = move || { r = r.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407); (r >> 33) as usize };
    for _ in 0..200_000 { let n = next() % 80; let b: Vec<u8> = (0..n).map(|_| if next() % 3 == 0 { 0 } else { next() as u8 % 12 }).collect(); let _ = mehar_olm::jni::run((next() % 10) as i32, &b); }
}
