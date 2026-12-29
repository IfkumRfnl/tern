// Independent RFC 8291 implementation (Node crypto). Proves the RFC vectors typed into RfcVectors.kt are the real ones
// and writes cross vectors for the Kotlin tests. Keys here are fixed test values, never used for anything else.
//   scripts\g.ps1 -Exec node data\push\src\test\oracle\webpush.mjs [--write]
import { createECDH, createHmac, createCipheriv, createHash } from 'node:crypto'
import { writeFileSync, readFileSync } from 'node:fs'
import assert from 'node:assert'

const b = (s) => Buffer.from(s, 'base64url')
const u = (x) => x.toString('base64url')
const hmac = (k, ...d) => d.reduce((h, x) => h.update(x), createHmac('sha256', k)).digest()
const ecdh = (priv) => { const e = createECDH('prime256v1'); e.setPrivateKey(priv); return e }

export function seal({ plain, uaPublic, auth, asPrivate, salt, pad, rs = 4096 }) {
  const as = ecdh(asPrivate), asPublic = as.getPublicKey()
  const shared = as.computeSecret(uaPublic)
  const prkKey = hmac(auth, shared)
  const ikm = hmac(prkKey, Buffer.concat([Buffer.from('WebPush: info\0'), uaPublic, asPublic]), Buffer.from([1]))
  const prk = hmac(salt, ikm)
  const cek = hmac(prk, Buffer.from('Content-Encoding: aes128gcm\0'), Buffer.from([1])).subarray(0, 16)
  const nonce = hmac(prk, Buffer.from('Content-Encoding: nonce\0'), Buffer.from([1])).subarray(0, 12)
  const c = createCipheriv('aes-128-gcm', cek, nonce)
  const ct = Buffer.concat([c.update(Buffer.concat([plain, Buffer.from([2]), Buffer.alloc(pad)])), c.final(), c.getAuthTag()])
  const head = Buffer.alloc(21); salt.copy(head); head.writeUInt32BE(rs, 16); head[20] = 65
  return { shared, ikm, prk, cek, nonce, asPublic, body: Buffer.concat([head, asPublic, ct]) }
}

// RFC 8291 section 5 and appendix A.
const rfc = {
  plain: b('V2hlbiBJIGdyb3cgdXAsIEkgd2FudCB0byBiZSBhIHdhdGVybWVsb24'),
  uaPublic: b('BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4'),
  auth: b('BTBZMqHH6r4Tts7J_aSIgg'), asPrivate: b('yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw'),
  salt: b('DGv6ra1nlYgDCS1FRnbzlw'), pad: 0,
}
const r = seal(rfc)
assert.equal(u(ecdh(b('q1dXpw3UpT5VOmu_cf_v6ih07Aems3njxI-JWgLcM94')).getPublicKey()), u(rfc.uaPublic))
assert.equal(u(r.asPublic), 'BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8')
assert.equal(u(r.shared), 'kyrL1jIIOHEzg3sM2ZWRHDRB62YACZhhSlknJ672kSs')
assert.equal(u(r.ikm), 'S4lYMb_L0FxCeq0WhDx813KgSYqU26kOyzWUdsXYyrg')
assert.equal(u(r.prk), '09_eUZGrsvxChDCGRCdkLiDXrReGOEVeSCdCcPBSJSc')
assert.equal(u(r.cek), 'oIhVW04MRdy2XN9CiKLxTg')
assert.equal(u(r.nonce), '4h_95klXJ5E_qnoN')
assert.equal(u(r.body), 'DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN')
console.log('RFC 8291 vector reproduced')

const h = (s, n = 32) => createHash('sha256').update(s).digest().subarray(0, n)
const uaPriv = h('tern-code test ua'), ua = ecdh(uaPriv), auth = h('tern-code test auth', 16)
const out = [['', 0], ['a', 408], ['ż𝄞 Tern', 100], ['x'.repeat(3993), 0]].map(([text, pad], i) => {
  const plain = Buffer.from(text)
  const s = seal({ plain, uaPublic: ua.getPublicKey(), auth, asPrivate: h(`as${i}`), salt: h(`salt${i}`, 16), pad })
  return { plain: u(plain), pad, uaPrivate: u(uaPriv), uaPublic: u(ua.getPublicKey()), auth: u(auth), body: u(s.body) }
})
const file = new URL('../resources/node-vectors.json', import.meta.url)
const text = JSON.stringify(out, null, 1) + '\n'
if (process.argv.includes('--write')) writeFileSync(file, text)
else assert.equal(readFileSync(file, 'utf8').replaceAll('\r\n', '\n'), text)
console.log(`${out.length} cross vectors ok`)
