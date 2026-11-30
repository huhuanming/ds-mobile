import test from 'node:test'
import assert from 'node:assert/strict'
import { execFileSync } from 'node:child_process'
import { writeFileSync, unlinkSync } from 'node:fs'

import { homedir } from 'node:os'
import { join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const dsBotLinkPath = process.env.DS_BOT_LINK_PATH ?? join(homedir(), '.dsh/profiles/desktop/node_modules/ds-bot/link.js')
const dsBotLink = await import(dsBotLinkPath)
const repoRoot = resolve(fileURLToPath(new URL('../..', import.meta.url)))
const {
  NoiseIkSession,
  createNoisePrologue,
  generateKeyPair,
  deviceIdFor,
  toBase64Url,
  fromBase64Url,
} = dsBotLink

test('Swift CryptoKit NoiseIKInitiator interoperates byte-for-byte with ds-bot Node NoiseIkSession', () => {
  const hostKeys = generateKeyPair()
  const clientKeys = generateKeyPair()
  const hostDeviceId = deviceIdFor(hostKeys.publicKey)
  const clientDeviceId = deviceIdFor(clientKeys.publicKey)
  const connectionId = 'conn-swift-interop-1'

  const responder = new NoiseIkSession({
    role: 'responder',
    localPrivateKey: hostKeys.privateKey,
    localPublicKey: hostKeys.publicKey,
    remotePublicKey: clientKeys.publicKey,
    prologue: createNoisePrologue(connectionId, hostDeviceId, clientDeviceId),
  })

  // Compile a tiny macOS Swift CLI using the exact iOS Base64Url.swift + NoiseIK.swift sources
  const driverPath = '/tmp/main.swift'
  const binPath = '/tmp/ds_noise_interop_driver'
  writeFileSync(driverPath, `
import Foundation

let args = CommandLine.arguments
let mode = args[1]
let clientPriv = args[2]
let hostPub = args[3]
let connId = args[4]
let hostId = args[5]
let clientId = args[6]

let prologue = try NoiseIKInitiator.makePrologue(connectionId: connId, hostDeviceId: hostId, clientDeviceId: clientId)
let initiator = try NoiseIKInitiator(localPrivateKeyBase64Url: clientPriv, remotePublicKeyBase64Url: hostPub, prologue: prologue)

if mode == "hs1" {
    let hs1 = try initiator.writeHandshakeMessage1(payload: Data("{\\"name\\":\\"SwiftPhone\\"}".utf8))
    // Print hs1 and wait on stdin for hs2 and encrypted server reply
    print(Base64Url.encode(hs1))
    fflush(stdout)
    guard let hs2Line = readLine() else { exit(2) }
    let hs2Bytes = try Base64Url.decode(hs2Line)
    let hostHello = try initiator.readHandshakeMessage2(hs2Bytes)
    print(String(data: hostHello, encoding: .utf8) ?? "")
    fflush(stdout)
    let msg = try initiator.encrypt(Data("hello-from-swift".utf8))
    print(Base64Url.encode(msg))
    fflush(stdout)
    guard let srvLine = readLine() else { exit(3) }
    let srvPlain = try initiator.decrypt(try Base64Url.decode(srvLine))
    print(String(data: srvPlain, encoding: .utf8) ?? "")
    fflush(stdout)
}
`)

  try {
    execFileSync('swiftc', [
      join(repoRoot, 'ios/DSMobile/Crypto/Base64Url.swift'),
      join(repoRoot, 'ios/DSMobile/Crypto/NoiseIK.swift'),
      driverPath,
      '-o',
      binPath,
    ], { stdio: 'pipe' })

    // Run interactively via node child_process.spawnSync? Even simpler: two-step or spawn!
    // Wait: let's use spawn for interactive pipe
  } finally {
    try { unlinkSync(driverPath) } catch {}
  }

  return new Promise((resolve, reject) => {
    import('node:child_process').then(({ spawn }) => {
      const proc = spawn(binPath, ['hs1', clientKeys.privateKey, hostKeys.publicKey, connectionId, hostDeviceId, clientDeviceId])
      const lines = []
      let buf = ''
      proc.stdout.on('data', (chunk) => {
        buf += chunk.toString('utf8')
        while (buf.includes('\n')) {
          const idx = buf.indexOf('\n')
          const line = buf.slice(0, idx).trim()
          buf = buf.slice(idx + 1)
          lines.push(line)
          try {
            if (lines.length === 1) {
              // Verify hs1 from Swift with ds-bot's Node responder!
              const hs1Payload = responder.readHandshake(fromBase64Url(line))
              assert.equal(new TextDecoder().decode(hs1Payload), '{"name":"SwiftPhone"}')
              const hs2 = responder.writeHandshake(new TextEncoder().encode('{"name":"MacHost"}'))
              proc.stdin.write(`${toBase64Url(hs2)}\n`)
            } else if (lines.length === 2) {
              assert.equal(line, '{"name":"MacHost"}')
            } else if (lines.length === 3) {
              // Decrypt transport message from Swift on Node responder!
              const pt = responder.decrypt(fromBase64Url(line))
              assert.equal(new TextDecoder().decode(pt), 'hello-from-swift')
              const replyCt = responder.encrypt(new TextEncoder().encode('hello-from-node-ds-bot'))
              proc.stdin.write(`${toBase64Url(replyCt)}\n`)
            } else if (lines.length === 4) {
              assert.equal(line, 'hello-from-node-ds-bot')
            }
          } catch (err) {
            proc.kill()
            reject(err)
          }
        }
      })
      proc.stderr.on('data', (d) => reject(new Error(d.toString())))
      proc.on('close', (code) => {
        try { unlinkSync(binPath) } catch {}
        if (code === 0 && lines.length === 4) resolve()
        else reject(new Error(`Swift interop exited with code ${code}, lines=${lines.length}`))
      })
    })
  })
})
