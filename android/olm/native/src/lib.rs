//! Glue between Kotlin and vodozemac (Matrix Olm). Every cryptographic operation is a call into vodozemac.
//!
//! What this layer adds is authentication of who a key belongs to:
//! * an identity is an Ed25519 key that signs its Curve25519 key;
//! * every one-time and fallback key is signed by that Ed25519 key and bound to its purpose;
//! * the encrypted payload names the sender's and the recipient's Ed25519 keys.
//!
//! State goes in and comes out as bytes. Kotlin stores it encrypted under an Android Keystore key.

pub mod jni;

use serde::{Deserialize, Serialize};
use vodozemac::olm::{Account, AccountPickle, OlmMessage, Session, SessionConfig, SessionPickle};
use vodozemac::{Curve25519PublicKey, Ed25519PublicKey, Ed25519Signature, KeyId};
use zeroize::Zeroizing;

pub const VERSION: &str = env!("VODOZEMAC");
const FORMAT: u8 = 1;
const IDENTITY_LEN: usize = 1 + 32 + 32 + 64;
const KEY_LEN: usize = 1 + 32 + 64;

#[derive(Debug, PartialEq, Eq)]
pub enum Fault {
    /// A signature, key or identity is wrong. Possible attack.
    Untrusted(&'static str),
    /// Damaged, repeated or not meant for this phone.
    CannotDecrypt(&'static str),
    /// A mistake in the app itself.
    Invalid(&'static str),
}
type Res<T> = Result<T, Fault>;

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Purpose { OneTime, Fallback }

fn identity_text(curve: &[u8]) -> Vec<u8> { [b"mehar-chat/1/identity\0".as_slice(), curve].concat() }
/// Bound to the purpose, so a server cannot pass a reusable key off as a one-time key.
fn key_text(p: Purpose, identity_curve: &[u8], key: &[u8]) -> Vec<u8> {
    let tag: &[u8] = match p { Purpose::OneTime => b"mehar-chat/1/one-time\0", Purpose::Fallback => b"mehar-chat/1/fallback\0" };
    [tag, identity_curve, key].concat()
}

#[derive(Clone, Copy)]
pub struct Identity { ed: Ed25519PublicKey, curve: Curve25519PublicKey }

impl Identity {
    /// Parses and checks the signature. There is no way to get an unchecked `Identity`.
    pub fn read(b: &[u8]) -> Res<Self> {
        if b.len() != IDENTITY_LEN || b[0] != FORMAT { return Err(Fault::Untrusted("identity format")); }
        let ed = Ed25519PublicKey::from_slice(b[1..33].try_into().unwrap()).map_err(|_| Fault::Untrusted("identity key"))?;
        let curve = Curve25519PublicKey::from_slice(&b[33..65]).map_err(|_| Fault::Untrusted("identity key"))?;
        if b[64] & 0x80 != 0 { return Err(Fault::Untrusted("identity key")); }
        verify(&ed, &identity_text(curve.as_bytes()), &b[65..])?;
        Ok(Self { ed, curve })
    }
    fn write(a: &Account) -> Vec<u8> {
        let curve = a.curve25519_key();
        [&[FORMAT][..], a.ed25519_key().as_bytes(), curve.as_bytes(), &a.sign(identity_text(curve.as_bytes())).to_bytes()].concat()
    }
}

fn verify(ed: &Ed25519PublicKey, text: &[u8], sig: &[u8]) -> Res<()> {
    let s = Ed25519Signature::from_slice(sig).map_err(|_| Fault::Untrusted("signature format"))?;
    ed.verify(text, &s).map_err(|_| Fault::Untrusted("signature"))
}

pub struct SignedKey { pub id: Vec<u8>, pub data: Vec<u8> }
fn sign_key(a: &Account, p: Purpose, id: &KeyId, k: &Curve25519PublicKey) -> SignedKey {
    let sig = a.sign(key_text(p, a.curve25519_key().as_bytes(), k.as_bytes())).to_bytes();
    SignedKey { id: id.to_base64().into_bytes(), data: [&[FORMAT][..], k.as_bytes(), &sig].concat() }
}

fn save<T: Serialize>(v: &T) -> Res<Zeroizing<Vec<u8>>> { serde_json::to_vec(v).map(Zeroizing::new).map_err(|_| Fault::Invalid("state")) }
fn load_account(b: &[u8]) -> Res<Account> { serde_json::from_slice::<AccountPickle>(b).map(Account::from_pickle).map_err(|_| Fault::Invalid("account state")) }

pub struct Keys { pub fallback: Vec<SignedKey>, pub one_time: Vec<SignedKey> }
/// Keys that exist here but are not yet confirmed as uploaded.
fn unpublished(a: &Account) -> Keys {
    Keys {
        fallback: a.fallback_key().iter().map(|(i, k)| sign_key(a, Purpose::Fallback, i, k)).collect(),
        one_time: a.one_time_keys().iter().map(|(i, k)| sign_key(a, Purpose::OneTime, i, k)).collect(),
    }
}

pub fn account_new(one_time: usize) -> Res<(Zeroizing<Vec<u8>>, Vec<u8>, Keys)> {
    let mut a = Account::new();
    a.generate_one_time_keys(one_time.min(100));
    a.generate_fallback_key();
    Ok((save(&a.pickle())?, Identity::write(&a), unpublished(&a)))
}
/// Reuses keys whose upload was never confirmed. Making new ones instead could push out a key the server still hands out.
pub fn account_more(state: &[u8], one_time: usize, rotate: bool) -> Res<(Zeroizing<Vec<u8>>, Keys)> {
    let mut a = load_account(state)?;
    let have = a.one_time_keys().len();
    if have < one_time { a.generate_one_time_keys((one_time - have).min(100)); }
    if rotate && a.fallback_key().is_empty() { a.generate_fallback_key(); }
    Ok((save(&a.pickle())?, unpublished(&a)))
}
pub fn account_published(state: &[u8]) -> Res<Zeroizing<Vec<u8>>> {
    let mut a = load_account(state)?;
    a.mark_keys_as_published();
    save(&a.pickle())
}

/// One Olm session plus whose it is.
#[derive(Serialize, Deserialize)]
struct Saved { mine: [u8; 32], theirs: [u8; 32], olm: SessionPickle }
fn save_session(s: &Session, mine: [u8; 32], theirs: [u8; 32]) -> Res<Zeroizing<Vec<u8>>> { save(&Saved { mine, theirs, olm: s.pickle() }) }
fn load_session(b: &[u8]) -> Res<(Session, [u8; 32], [u8; 32])> {
    serde_json::from_slice::<Saved>(b).map(|s| (Session::from_pickle(s.olm), s.mine, s.theirs)).map_err(|_| Fault::Invalid("session state"))
}

pub fn session_start(account: &[u8], identity: &[u8], purpose: Purpose, key: &[u8]) -> Res<Zeroizing<Vec<u8>>> {
    let (a, them) = (load_account(account)?, Identity::read(identity)?);
    if key.len() != KEY_LEN || key[0] != FORMAT { return Err(Fault::Untrusted("key format")); }
    verify(&them.ed, &key_text(purpose, them.curve.as_bytes(), &key[1..33]), &key[33..])?;
    let k = Curve25519PublicKey::from_slice(&key[1..33]).map_err(|_| Fault::Untrusted("key"))?;
    // vodozemac refuses here if any Diffie-Hellman result is all zero.
    let s = a.create_outbound_session(SessionConfig::version_1(), them.curve, k).map_err(|_| Fault::Untrusted("insecure public key"))?;
    save_session(&s, *a.ed25519_key().as_bytes(), *them.ed.as_bytes())
}

pub fn encrypt(session: &[u8], plain: &[u8]) -> Res<(Zeroizing<Vec<u8>>, u8, Vec<u8>)> {
    let (mut s, mine, theirs) = load_session(session)?;
    let body = Zeroizing::new([mine.as_slice(), theirs.as_slice(), plain].concat());
    let (t, c) = s.encrypt(body.as_slice()).map_err(|_| Fault::Untrusted("insecure ratchet key"))?.to_parts();
    Ok((save_session(&s, mine, theirs)?, t as u8, c))
}

pub struct Opened { pub account: Option<Zeroizing<Vec<u8>>>, pub plain: Zeroizing<Vec<u8>>, pub sessions: Vec<Zeroizing<Vec<u8>>> }

pub fn decrypt(account: &[u8], identity: &[u8], kind: u8, cipher: &[u8], sessions: &[&[u8]]) -> Res<Opened> {
    let them = Identity::read(identity)?;
    let msg = OlmMessage::from_parts(kind as usize, cipher).map_err(|_| Fault::CannotDecrypt("damaged message"))?;
    // One message, one encoding. Otherwise a server could make look-alike copies: X25519 ignores the top bit of a key.
    let high = |k: Curve25519PublicKey| k.as_bytes()[31] & 0x80 != 0;
    let odd = match &msg { OlmMessage::PreKey(p) => high(p.identity_key()) || high(p.base_key()) || high(p.one_time_key()), OlmMessage::Normal(_) => false };
    if odd || msg.to_parts().1 != cipher { return Err(Fault::CannotDecrypt("unusual encoding")); }
    let mut a = load_account(account)?;
    let mine = *a.ed25519_key().as_bytes();
    let theirs = *them.ed.as_bytes();
    let rest = |skip: Option<usize>| sessions.iter().enumerate().filter(move |(i, _)| Some(*i) != skip).map(|(_, s)| Zeroizing::new(s.to_vec()));

    for (i, raw) in sessions.iter().enumerate() {
        let (mut s, m, t) = load_session(raw)?;
        if m != mine || t != theirs { return Err(Fault::Untrusted("session belongs to another identity")); }
        let same = match &msg { OlmMessage::PreKey(p) => p.session_keys() == s.session_keys(), OlmMessage::Normal(_) => false };
        if matches!(msg, OlmMessage::PreKey(_)) && !same { continue; }
        match s.decrypt(&msg) {
            Ok(p) => {
                let plain = unwrap(p, &theirs, &mine)?;
                let mut out = vec![save_session(&s, mine, theirs)?];
                out.extend(rest(Some(i)));
                return Ok(Opened { account: None, plain, sessions: out });
            }
            Err(_) if same => return Err(Fault::CannotDecrypt("message already used or damaged")),
            Err(_) => {}
        }
    }
    let OlmMessage::PreKey(p) = &msg else { return Err(Fault::CannotDecrypt("no session fits")) };
    // Checks that the message carries the identity we verified, and refuses all-zero Diffie-Hellman results.
    let made = a.create_inbound_session(SessionConfig::version_1(), them.curve, p).map_err(|_| Fault::CannotDecrypt("cannot start session"))?;
    let plain = unwrap(made.plaintext, &theirs, &mine)?;
    let mut out = vec![save_session(&made.session, mine, theirs)?];
    out.extend(rest(None));
    Ok(Opened { account: Some(save(&a.pickle())?), plain, sessions: out })
}

/// The names inside the encryption must match who it came from and who we are.
fn unwrap(body: Vec<u8>, from: &[u8; 32], to: &[u8; 32]) -> Res<Zeroizing<Vec<u8>>> {
    let body = Zeroizing::new(body);
    if body.len() < 64 || body[..32] != from[..] || body[32..64] != to[..] { return Err(Fault::Untrusted("message names another person")); }
    Ok(Zeroizing::new(body[64..].to_vec()))
}

/// The Ed25519 identity key as hex in groups of four, for two people to compare.
pub fn fingerprint(identity: &[u8]) -> Res<String> {
    let hex: String = Identity::read(identity)?.ed.as_bytes().iter().map(|b| format!("{b:02X}")).collect();
    Ok(hex.as_bytes().chunks(4).map(|c| std::str::from_utf8(c).unwrap()).collect::<Vec<_>>().join(" "))
}
